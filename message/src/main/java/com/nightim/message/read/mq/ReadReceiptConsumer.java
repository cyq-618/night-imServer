package com.nightim.message.read.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.ReadReceiptEvent;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.read.service.ConversationReadCursorService;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 已读事件消费：逐条校验发送者、会话与读者资格，推进成员水位后放入缓冲。 非法事件直接丢弃；数据库异常返回重试，重复消费由水位 GREATEST 与 JSON 去重保证幂等。 */
@Component
public class ReadReceiptConsumer implements MessageListenerConcurrently {

  private static final Logger log = LoggerFactory.getLogger(ReadReceiptConsumer.class);

  private final ImMessageMapper messageMapper;
  private final MessageConversationMapper conversationMapper;
  private final ConversationReadCursorService readCursorService;
  private final ReadReceiptBuffer buffer;
  private final ReadReceiptFlushService flushService;
  private final ReadReceiptMetrics metrics;
  private final ObjectMapper objectMapper;
  private final int flushMaxEvents;

  /** 创建已读事件监听器。 */
  public ReadReceiptConsumer(
      ImMessageMapper messageMapper,
      MessageConversationMapper conversationMapper,
      ConversationReadCursorService readCursorService,
      ReadReceiptBuffer buffer,
      ReadReceiptFlushService flushService,
      ReadReceiptMetrics metrics,
      ObjectMapper objectMapper,
      ReadReceiptMqProperties properties) {
    this.messageMapper = messageMapper;
    this.conversationMapper = conversationMapper;
    this.readCursorService = readCursorService;
    this.buffer = buffer;
    this.flushService = flushService;
    this.metrics = metrics;
    this.objectMapper = objectMapper;
    this.flushMaxEvents = properties.flushMaxEvents();
  }

  /** 消费一批已读事件；缓冲达到阈值时同步落库，未达阈值由定时任务 flush。 */
  @Override
  public ConsumeConcurrentlyStatus consumeMessage(
      List<MessageExt> messages, ConsumeConcurrentlyContext context) {
    for (MessageExt raw : messages) {
      ReadReceiptEvent event;
      try {
        event = objectMapper.readValue(raw.getBody(), ReadReceiptEvent.class);
      } catch (Exception e) {
        metrics.invalid();
        log.debug("Invalid read receipt event: msgId={}, error={}", raw.getMsgId(), e.toString());
        continue;
      }
      try {
        Long messageId = accept(event);
        if (messageId == null) {
          metrics.invalid();
          continue;
        }
        if (!buffer.add(event.tenantId(), event.senderId(), messageId, event.readerId())) {
          metrics.dropped();
          log.warn(
              "Read receipt buffer full, dropped event: tenantId={}, messageId={}",
              event.tenantId(),
              event.messageId());
        }
      } catch (Exception e) {
        log.warn(
            "Read receipt consume failed, will retry: msgId={}, error={}",
            raw.getMsgId(),
            e.toString());
        return ConsumeConcurrentlyStatus.RECONSUME_LATER;
      }
    }
    if (buffer.size() >= flushMaxEvents) {
      List<ReadReceiptBuffer.Snapshot> snapshots = buffer.drainAll();
      try {
        flushService.flush(snapshots);
        metrics.flushSuccess();
      } catch (Exception e) {
        buffer.restore(snapshots);
        log.warn("Read receipt flush failed after threshold, will retry: {}", e.toString());
        metrics.flushFailure();
        return ConsumeConcurrentlyStatus.RECONSUME_LATER;
      }
    }
    return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
  }

  /**
   * 校验事件：消息存在、发送者与 seq 匹配、会话 ACTIVE、读者仍是成员且不是发送者。 水位用数据库里的权威 seq，避免客户端伪造大 seq；返回数值消息 ID，非法返回 null。
   */
  private Long accept(ReadReceiptEvent event) {
    if (event.tenantId() <= 0
        || event.senderId() <= 0
        || event.readerId() <= 0
        || event.conversationId() <= 0
        || event.seq() <= 0
        || event.messageId() == null
        || event.messageId().isBlank()) {
      return null;
    }
    if (event.senderId() == event.readerId()) {
      return null;
    }
    ImMessage message = messageMapper.selectByMessageUuid(event.tenantId(), event.messageId());
    if (message == null || message.getSeq() == null || message.getSeq() <= 0) {
      return null;
    }
    if (message.getSenderMemberId() == null || message.getSenderMemberId() != event.senderId()) {
      return null;
    }
    if (message.getConversationId() == null
        || message.getConversationId() != event.conversationId()) {
      return null;
    }
    ConversationRow conversation =
        conversationMapper.selectActiveById(event.tenantId(), event.conversationId());
    if (conversation == null) {
      return null;
    }
    if (conversationMapper.countMember(event.tenantId(), event.conversationId(), event.readerId())
        == 0) {
      return null;
    }
    // 水位只服务未读/红点；精确已读事实仍由 read_members 决定。
    readCursorService.advance(
        event.tenantId(), event.conversationId(), event.readerId(), message.getSeq());
    metrics.accepted();
    return message.getId();
  }
}
