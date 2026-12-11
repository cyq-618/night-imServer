package com.nightim.message.message.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.message.conversation.cache.GroupMemberCache;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.message.dto.MessagePayload;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mq.MessageEventPublisher;
import com.nightim.message.message.mq.MessageMqProperties;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Message 群模块的接收成员展开与副本生成。副本不入库，也不复制到权威消息表； 接收成员按固定大小分片，一片对应一条 MQ 事件，事件内携带这一片的成员列表。 Dispatch
 * 只按事件里的成员列表投递，不查询群成员结构。 附件消息的 fileName/fileSize 等元数据从已提交的 payload_json 读取，保证事件与权威正文一致。
 */
@Service
public class MessageRecipientExpansionService {

  private static final Logger log = LoggerFactory.getLogger(MessageRecipientExpansionService.class);

  private static final String GROUP = "GROUP";

  private final MessageConversationMapper conversationMapper;
  private final GroupMemberCache groupMemberCache;
  private final MessageEventPublisher publisher;
  private final MessageMqProperties mqProperties;
  private final ObjectMapper objectMapper;

  /** 创建接收成员展开服务。 */
  public MessageRecipientExpansionService(
      MessageConversationMapper conversationMapper,
      GroupMemberCache groupMemberCache,
      MessageEventPublisher publisher,
      MessageMqProperties mqProperties,
      ObjectMapper objectMapper) {
    this.conversationMapper = conversationMapper;
    this.groupMemberCache = groupMemberCache;
    this.publisher = publisher;
    this.mqProperties = mqProperties;
    this.objectMapper = objectMapper;
  }

  /**
   * 消息提交后展开接收成员：群聊去掉发送者，单聊取对端；按 fanoutShardSize 切片后逐片发布事件。 MQ
   * 关闭时直接返回，不做成员展开与查询；会话类型由持久化结果透传，不再回查会话表。
   */
  public void publishCopies(
      ImMessage message, String conversationType, SendMessageCommand command) {
    if (!mqProperties.enabled()) {
      return;
    }
    List<Long> recipients;
    if (GROUP.equals(conversationType)) {
      recipients =
          groupMemberCache.getMemberIds(message.getTenantId(), message.getConversationId()).stream()
              .filter(memberId -> !memberId.equals(message.getSenderMemberId()))
              .toList();
    } else {
      recipients =
          conversationMapper.selectRecipientMemberIds(
              message.getTenantId(), message.getConversationId(), message.getSenderMemberId());
    }
    if (recipients.isEmpty()) {
      return;
    }

    MessagePayload payload = payload(message, command);
    String copySeparator = GROUP.equals(conversationType) ? "|G|" : "|S|";
    long serverTimestamp = System.currentTimeMillis();
    int shardSize = mqProperties.fanoutShardSize();
    int totalShards = (recipients.size() + shardSize - 1) / shardSize;
    for (int shardIndex = 0; shardIndex < totalShards; shardIndex++) {
      int from = shardIndex * shardSize;
      List<Long> shard =
          List.copyOf(recipients.subList(from, Math.min(from + shardSize, recipients.size())));
      publisher.publish(
          new MessageCreatedEvent(
              message.getMessageUuid() + copySeparator + shardIndex,
              message.getId(),
              message.getMessageUuid(),
              message.getTenantId(),
              message.getConversationId(),
              conversationType,
              message.getSeq(),
              message.getSenderMemberId(),
              command.deviceId(),
              message.getClientMsgId(),
              message.getMsgType(),
              payload.text(),
              payload.fileId(),
              payload.fileName(),
              payload.fileSize() == null ? 0L : payload.fileSize(),
              payload.contentType(),
              payload.checksum(),
              command.clientTimestamp(),
              serverTimestamp,
              shard.get(0),
              shard,
              shardIndex,
              totalShards));
    }
    log.debug(
        "Message copies published: tenantId={}, conversationId={}, messageId={}, recipientCount={}, shardCount={}",
        message.getTenantId(),
        message.getConversationId(),
        message.getId(),
        recipients.size(),
        totalShards);
  }

  /** 从已提交的 payload_json 还原正文与附件引用；解析失败时退回命令中的文本，避免中断事件发布。 */
  private MessagePayload payload(ImMessage message, SendMessageCommand command) {
    try {
      if (message.getPayloadJson() != null) {
        return objectMapper.readValue(message.getPayloadJson(), MessagePayload.class);
      }
    } catch (JsonProcessingException | IllegalArgumentException e) {
      log.warn(
          "Cannot parse message payload before publishing: messageId={}, error={}",
          message.getMessageUuid(),
          e.toString());
    }
    return new MessagePayload(command.text(), null, null, null, null, null);
  }
}
