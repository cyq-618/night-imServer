package com.nightim.dispatch.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.MessageRecalledEvent;
import com.nightim.dispatch.push.RecallPushDispatcher;
import java.util.ArrayList;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 消费消息撤回事件并投递在线设备。始终返回 CONSUME_SUCCESS： 撤回实时推送允许丢失，离线与失败由撤回同步补偿接口补齐，不重投放大重复。 */
public class MessageRecalledConsumer implements MessageListenerConcurrently {

  private static final Logger log = LoggerFactory.getLogger(MessageRecalledConsumer.class);

  private final ObjectMapper objectMapper;
  private final RecallPushDispatcher dispatcher;

  /** 创建撤回事件监听器。 */
  public MessageRecalledConsumer(ObjectMapper objectMapper, RecallPushDispatcher dispatcher) {
    this.objectMapper = objectMapper;
    this.dispatcher = dispatcher;
  }

  /** 解析撤回事件并投递在线设备；坏消息丢弃，投递失败也不重投。 */
  @Override
  public ConsumeConcurrentlyStatus consumeMessage(
      List<MessageExt> messages, ConsumeConcurrentlyContext context) {
    List<MessageRecalledEvent> events = new ArrayList<>(messages.size());
    for (MessageExt message : messages) {
      try {
        events.add(objectMapper.readValue(message.getBody(), MessageRecalledEvent.class));
      } catch (Exception e) {
        log.warn(
            "Discard malformed MessageRecalled event: mqMessageId={}, error={}",
            message.getMsgId(),
            e.toString());
      }
    }
    if (events.isEmpty()) {
      return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    }
    try {
      dispatcher.dispatch(events);
    } catch (RuntimeException e) {
      log.warn("Recall dispatch failed: eventCount={}, error={}", events.size(), e.toString());
    }
    return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
  }
}
