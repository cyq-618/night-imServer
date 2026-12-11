package com.nightim.message.search.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.message.dto.MessagePayload;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.recall.dto.RecallOutcome;
import com.nightim.message.search.config.MessageSearchProperties;
import com.nightim.message.search.dto.MessageSearchDocument;
import com.nightim.message.search.store.MessageSearchStore;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/** 搜索索引的派生写入。发送/撤回事务提交后异步执行，ES 失败只降级搜索， 不回滚消息、不延迟 SEND_ACK，也不影响 MQ 投递。 */
@Service
public class MessageSearchIndexService {

  private static final Logger log = LoggerFactory.getLogger(MessageSearchIndexService.class);

  private final MessageSearchStore store;
  private final MessageConversationMapper conversationMapper;
  private final ObjectMapper objectMapper;
  private final MessageSearchProperties properties;
  private final Executor messageSearchExecutor;

  /** 创建搜索索引写入服务。 */
  public MessageSearchIndexService(
      MessageSearchStore store,
      MessageConversationMapper conversationMapper,
      ObjectMapper objectMapper,
      MessageSearchProperties properties,
      @Qualifier("messageSearchExecutor") Executor messageSearchExecutor) {
    this.store = store;
    this.conversationMapper = conversationMapper;
    this.objectMapper = objectMapper;
    this.properties = properties;
    this.messageSearchExecutor = messageSearchExecutor;
  }

  /** 发送提交后异步写索引；会话类型缺失只告警并跳过，不影响主链路。 */
  public void indexAfterCommit(ImMessage message) {
    submit(
        () -> {
          String conversationType =
              conversationMapper.selectConversationType(
                  message.getTenantId(), message.getConversationId());
          if (conversationType == null) {
            log.warn(
                "Search index skipped, conversation type missing: tenantId={}, conversationId={}, messageId={}",
                message.getTenantId(),
                message.getConversationId(),
                message.getMessageUuid());
            return;
          }
          index(message, conversationType);
        });
  }

  /** 撤回提交后异步把索引文档标记为已撤回，失败不影响撤回结果。 */
  public void markRecalledAfterCommit(RecallOutcome outcome) {
    submit(
        () -> store.markRecalled(outcome.tenantId(), outcome.messageUuid(), outcome.recalledAt()));
  }

  /** 历史重建直接走同步调用，失败由内部重建接口返回，不能静默吞掉。 */
  public void index(ImMessage message, String conversationType) {
    store.index(document(message, conversationType));
  }

  /** 把权威消息映射为派生索引文档；已撤回消息只保留撤回标记，不写正文与附件元数据。 */
  public MessageSearchDocument document(ImMessage message, String conversationType) {
    MessagePayload payload = payload(message);
    boolean recalled = message.getRecalledAt() != null;
    // 已撤回消息只保留撤回标记，不把正文/附件元数据写进派生索引。
    String text = recalled || payload == null ? null : payload.text();
    String fileName = recalled || payload == null ? null : payload.fileName();
    Long fileSize = recalled || payload == null ? null : payload.fileSize();
    String contentType = recalled || payload == null ? null : payload.contentType();
    Long recalledAt = recalled ? epochMillis(message.getRecalledAt()) : null;
    return new MessageSearchDocument(
        message.getMessageUuid(),
        message.getTenantId(),
        message.getConversationId(),
        conversationType,
        message.getSeq() == null ? 0L : message.getSeq(),
        message.getSenderMemberId(),
        message.getMsgType(),
        text,
        fileName,
        fileSize,
        contentType,
        message.getCreatedAt() == null
            ? System.currentTimeMillis()
            : epochMillis(message.getCreatedAt()),
        recalled,
        recalledAt);
  }

  /** 解析 payload_json，空值或解析失败返回 null。 */
  private MessagePayload payload(ImMessage message) {
    if (message.getPayloadJson() == null || message.getPayloadJson().isBlank()) {
      return null;
    }
    try {
      return objectMapper.readValue(message.getPayloadJson(), MessagePayload.class);
    } catch (Exception e) {
      log.warn(
          "Search index payload parse failed: tenantId={}, messageId={}, error={}",
          message.getTenantId(),
          message.getMessageUuid(),
          e.toString());
      return null;
    }
  }

  /** 搜索关闭时直接跳过；异步执行失败只告警，队列满则丢弃并由重建接口修复。 */
  private void submit(Runnable task) {
    if (!properties.enabled()) {
      return;
    }
    try {
      messageSearchExecutor.execute(
          () -> {
            try {
              task.run();
            } catch (RuntimeException e) {
              log.warn("Search index task failed: error={}", e.toString());
            }
          });
    } catch (RejectedExecutionException e) {
      log.warn("Search index task rejected, reindex is required");
    }
  }

  /** 把本地时间转换为毫秒时间戳。 */
  private static long epochMillis(LocalDateTime time) {
    return time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
  }
}
