package com.nightim.message.recall.service;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.error.MessageErrorCode;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.recall.dto.RecallItemView;
import com.nightim.message.recall.dto.RecallOutcome;
import com.nightim.message.recall.dto.RecallResultView;
import com.nightim.message.recall.dto.RecallSyncView;
import com.nightim.message.search.service.MessageSearchIndexService;
import com.nightim.message.sync.MessageSyncProperties;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/**
 * 撤回编排与撤回同步补偿。
 *
 * <p>撤回事务提交后才异步展开目标成员并发布 MQ；发布失败只记录日志，结果由 撤回同步补偿接口兜底。撤回不物理删除、不改变 seq。
 */
@Service
public class MessageRecallService {

  private static final Logger log = LoggerFactory.getLogger(MessageRecallService.class);

  private final MessageRecallPersistenceService persistenceService;
  private final MessageRecallEventService eventService;
  private final ImMessageMapper messageMapper;
  private final MessageConversationMapper conversationMapper;
  private final MessageSyncProperties syncProperties;
  private final MessageSearchIndexService searchIndexService;
  private final Executor messageEventExecutor;

  /** 创建撤回编排服务。 */
  public MessageRecallService(
      MessageRecallPersistenceService persistenceService,
      MessageRecallEventService eventService,
      ImMessageMapper messageMapper,
      MessageConversationMapper conversationMapper,
      MessageSyncProperties syncProperties,
      MessageSearchIndexService searchIndexService,
      @Qualifier("messageEventExecutor") Executor messageEventExecutor) {
    this.persistenceService = persistenceService;
    this.eventService = eventService;
    this.messageMapper = messageMapper;
    this.conversationMapper = conversationMapper;
    this.syncProperties = syncProperties;
    this.searchIndexService = searchIndexService;
    this.messageEventExecutor = messageEventExecutor;
  }

  /** 撤回入口：仅首次撤回时在事务提交后异步发布事件与更新索引，重复撤回幂等返回。 */
  public RecallResultView recall(long tenantId, long operatorMemberId, String messageUuid) {
    RecallOutcome outcome = persistenceService.recall(tenantId, operatorMemberId, messageUuid);
    if (outcome.newlyRecalled()) {
      publishAfterCommit(outcome);
    }
    return new RecallResultView(
        outcome.messageUuid(), outcome.conversationId(), outcome.recalledAt());
  }

  /** 撤回补偿：按 recalledAt 升序分页。页满时只推进到边界前 1ms， 让同毫秒的记录在下一轮重新返回；客户端按 messageId 幂等应用。 */
  public RecallSyncView listRecalls(
      long tenantId, long memberId, long conversationId, Long afterRecalledAt, Integer limit) {
    long cursor = cursor(afterRecalledAt);
    int pageSize = pageSize(limit);
    requireConversation(tenantId, memberId, conversationId);

    List<ImMessage> rows =
        messageMapper.selectRecallsAfter(
            tenantId, conversationId, toLocalDateTime(cursor), pageSize + 1);
    boolean hasMore = rows.size() > pageSize;
    List<ImMessage> page = hasMore ? rows.subList(0, pageSize) : rows;

    List<RecallItemView> items =
        page.stream()
            .map(
                message ->
                    new RecallItemView(
                        message.getMessageUuid(),
                        message.getSeq(),
                        epochMillis(message.getRecalledAt()),
                        message.getRecalledByMemberId() == null
                            ? message.getSenderMemberId()
                            : message.getRecalledByMemberId()))
            .toList();
    long scannedThrough = scannedThrough(cursor, items, hasMore);
    return new RecallSyncView(conversationId, items, scannedThrough);
  }

  /** 事务提交后异步发布撤回事件并更新搜索索引；失败只记日志，由补偿接口兜底。 */
  private void publishAfterCommit(RecallOutcome outcome) {
    try {
      messageEventExecutor.execute(
          () -> {
            try {
              eventService.publish(outcome);
            } catch (RuntimeException e) {
              log.warn(
                  "Post-commit recall publish failed: tenantId={}, conversationId={}, messageId={}, error={}",
                  outcome.tenantId(),
                  outcome.conversationId(),
                  outcome.messageUuid(),
                  e.toString());
            }
            try {
              searchIndexService.markRecalledAfterCommit(outcome);
            } catch (RuntimeException e) {
              log.warn(
                  "Post-commit recall index submit failed: tenantId={}, messageId={}, error={}",
                  outcome.tenantId(),
                  outcome.messageUuid(),
                  e.toString());
            }
          });
    } catch (RejectedExecutionException e) {
      log.warn(
          "Post-commit recall publish rejected: tenantId={}, conversationId={}, messageId={}",
          outcome.tenantId(),
          outcome.conversationId(),
          outcome.messageUuid());
    }
  }

  /** 校验会话存在且请求者仍是成员，否则拒绝补偿查询。 */
  private void requireConversation(long tenantId, long memberId, long conversationId) {
    ConversationRow conversation = conversationMapper.selectActiveById(tenantId, conversationId);
    if (conversation == null) {
      throw new BusinessException(MessageErrorCode.CONVERSATION_NOT_FOUND);
    }
    if (conversationMapper.countMember(tenantId, conversationId, memberId) == 0) {
      throw new BusinessException(MessageErrorCode.NOT_CONVERSATION_MEMBER);
    }
  }

  /** 推进补偿游标：页满时回退 1ms 防漏同毫秒记录，整页同毫秒则直接前进避免原地打转。 */
  private static long scannedThrough(long cursor, List<RecallItemView> items, boolean hasMore) {
    if (items.isEmpty()) {
      return cursor;
    }
    long first = items.get(0).recalledAt();
    long last = items.get(items.size() - 1).recalledAt();
    if (!hasMore) {
      return Math.max(cursor, last);
    }
    if (first == last) {
      // 整页同一毫秒：继续回退会原地打转，直接推进；漏掉的同毫秒记录由消息同步的 recalled 字段兜底。
      return Math.max(cursor, last);
    }
    // 边界同毫秒可能还有未返回的记录，游标回退 1ms 保证下一轮重新取回。
    return Math.max(cursor, last - 1);
  }

  /** 解析分页大小，未传用默认值，越界抛 40001。 */
  private int pageSize(Integer limit) {
    if (limit == null) {
      return syncProperties.defaultPageSize();
    }
    if (limit <= 0 || limit > syncProperties.maxPageSize()) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return limit;
  }

  /** 解析撤回补偿游标，空值为 0，负数抛 40001。 */
  private static long cursor(Long afterRecalledAt) {
    if (afterRecalledAt == null) {
      return 0L;
    }
    if (afterRecalledAt < 0) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return afterRecalledAt;
  }

  /** 把毫秒时间戳转换为本地时间。 */
  private static LocalDateTime toLocalDateTime(long epochMillis) {
    return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault());
  }

  /** 把本地时间转换为毫秒时间戳，空值返回 0。 */
  private static long epochMillis(LocalDateTime time) {
    return time == null ? 0L : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
  }
}
