package com.nightim.dispatch.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.dispatch.metrics.PushBatchMetrics;
import com.nightim.dispatch.push.PushDispatcher;
import java.util.ArrayList;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 消费 MessageCreated 分片事件。一个 MQ 批次内的所有事件合并投递， 便于按 Connect 节点一次性聚合 PushBatch，而不是逐消息 RPC。
 *
 * <p>始终返回 CONSUME_SUCCESS：实时推送是尽力而为，失败由设备同步水位兜底； 若返回重投会在节点短暂故障时放大重复推送。坏消息只丢弃并记录 msgId。
 */
public class MessageCreatedConsumer implements MessageListenerConcurrently {

  private static final Logger log = LoggerFactory.getLogger(MessageCreatedConsumer.class);

  private final ObjectMapper objectMapper;
  private final PushDispatcher dispatcher;
  private final PushBatchMetrics metrics;

  /** 创建消息创建事件监听器。 */
  public MessageCreatedConsumer(
      ObjectMapper objectMapper, PushDispatcher dispatcher, PushBatchMetrics metrics) {
    this.objectMapper = objectMapper;
    this.dispatcher = dispatcher;
    this.metrics = metrics;
  }

  /** 解析一批 MQ 事件并交给 Dispatch 统一投递；坏消息丢弃，处理失败也不重投，避免重复推送放大。 */
  @Override
  public ConsumeConcurrentlyStatus consumeMessage(
      List<MessageExt> messages, ConsumeConcurrentlyContext context) {
    List<MessageCreatedEvent> events = new ArrayList<>(messages.size());
    for (MessageExt message : messages) {
      try {
        events.add(objectMapper.readValue(message.getBody(), MessageCreatedEvent.class));
      } catch (Exception e) {
        log.warn(
            "Discard malformed MessageCreated event: mqMessageId={}, error={}",
            message.getMsgId(),
            e.toString());
      }
    }
    if (events.isEmpty()) {
      return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    }
    try {
      metrics.record(dispatcher.dispatch(events));
    } catch (RuntimeException e) {
      metrics.batchFailed();
      // 不重投：本批已做进程内去重，重投也只会被当作重复；可靠性由同步补齐。
      log.warn("Dispatch batch failed: eventCount={}, error={}", events.size(), e.toString());
    }
    return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
  }
}
