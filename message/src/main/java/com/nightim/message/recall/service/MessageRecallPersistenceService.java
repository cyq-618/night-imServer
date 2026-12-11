package com.nightim.message.recall.service;

import com.nightim.common.error.BusinessException;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.error.MessageErrorCode;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.recall.config.RecallProperties;
import com.nightim.message.recall.dto.RecallOutcome;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 撤回事务：只做权限、窗口与状态更新，不发起网络调用。 发送者撤回自己的消息用发送者窗口；群主/管理员撤回他人消息用群管理窗口。 事件发布由编排层在事务提交后异步执行，避免 MQ
 * 抖动拖长接口响应。
 */
@Service
public class MessageRecallPersistenceService {

  private static final String GROUP_OWNER = "OWNER";
  private static final String GROUP_ADMIN = "ADMIN";

  private final ImMessageMapper messageMapper;
  private final MessageConversationMapper conversationMapper;
  private final RecallProperties properties;

  /** 创建撤回事务服务。 */
  public MessageRecallPersistenceService(
      ImMessageMapper messageMapper,
      MessageConversationMapper conversationMapper,
      RecallProperties properties) {
    this.messageMapper = messageMapper;
    this.conversationMapper = conversationMapper;
    this.properties = properties;
  }

  /** 撤回事务：校验权限与时间窗口后条件更新状态；并发撤回已生效时按幂等返回首次结果。 */
  @Transactional
  public RecallOutcome recall(long tenantId, long operatorMemberId, String messageUuid) {
    ImMessage message = messageMapper.selectByMessageUuid(tenantId, messageUuid);
    if (message == null) {
      throw new BusinessException(MessageErrorCode.MESSAGE_NOT_FOUND);
    }

    boolean sender =
        message.getSenderMemberId() != null && message.getSenderMemberId() == operatorMemberId;
    if (!sender && !isGroupOwnerOrAdmin(tenantId, message.getConversationId(), operatorMemberId)) {
      throw new BusinessException(MessageErrorCode.MESSAGE_RECALL_FORBIDDEN);
    }
    if (message.getRecalledAt() != null) {
      return outcome(message, recalledBy(message), message.getRecalledAt(), false);
    }

    Duration limit = sender ? properties.window() : properties.adminWindow();
    LocalDateTime now = LocalDateTime.now();
    LocalDateTime notBefore = now.minus(limit);
    if (message.getCreatedAt() != null && message.getCreatedAt().isBefore(notBefore)) {
      throw new BusinessException(MessageErrorCode.MESSAGE_RECALL_EXPIRED);
    }

    if (messageMapper.markRecalled(tenantId, message.getId(), operatorMemberId, now, notBefore)
        == 1) {
      return outcome(message, operatorMemberId, now, true);
    }

    // 条件更新失败：并发撤回已抢先写入，或时间刚好越过窗口边界。重新读取后判定。
    ImMessage latest = messageMapper.selectByMessageUuid(tenantId, messageUuid);
    if (latest != null && latest.getRecalledAt() != null) {
      return outcome(latest, recalledBy(latest), latest.getRecalledAt(), false);
    }
    throw new BusinessException(MessageErrorCode.MESSAGE_RECALL_EXPIRED);
  }

  /** 只有群主或管理员才能撤回他人消息。 */
  private boolean isGroupOwnerOrAdmin(long tenantId, long conversationId, long memberId) {
    String role = conversationMapper.selectGroupRoleCode(tenantId, conversationId, memberId);
    return GROUP_OWNER.equals(role) || GROUP_ADMIN.equals(role);
  }

  /** 取实际撤回操作者，缺失时回退发送者。 */
  private static long recalledBy(ImMessage message) {
    return message.getRecalledByMemberId() == null
        ? message.getSenderMemberId()
        : message.getRecalledByMemberId();
  }

  /** 把消息与撤回信息组装为事务结果。 */
  private static RecallOutcome outcome(
      ImMessage message, long operatorMemberId, LocalDateTime recalledAt, boolean newlyRecalled) {
    return new RecallOutcome(
        message.getTenantId(),
        message.getMessageUuid(),
        message.getConversationId(),
        message.getSeq(),
        message.getSenderMemberId(),
        operatorMemberId,
        epochMillis(recalledAt),
        newlyRecalled);
  }

  /** 把本地时间转换为毫秒时间戳，空值返回 0。 */
  private static long epochMillis(LocalDateTime time) {
    return time == null ? 0L : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
  }
}
