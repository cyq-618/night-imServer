package com.nightim.dispatch.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.MessageRecalledEvent;
import com.nightim.dispatch.metrics.DispatchPerfMetrics;
import com.nightim.dispatch.push.RecallPushDispatcher;
import java.util.ArrayList;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 消费消息撤回事件并投递在线设备。始终返回 CONSUME_SUCCESS： 撤回实时推送允许丢失，离线与失败由撤回同步补偿接口补齐，不重投放大重复；失败消息写入死信队列供人工检查。 */
public class MessageRecalledConsumer implements MessageListenerConcurrently {

  private static final Logger log = LoggerFactory.getLogger(MessageRecalledConsumer.class);

  private final ObjectMapper objectMapper;
  private final RecallPushDispatcher dispatcher;
  private final DeadLetterQueue deadLetterQueue;
  private final String topic;
  private final DispatchPerfMetrics perfMetrics;

  /** 创建撤回事件监听器（默认不带回调阶段指标）。 */
  public MessageRecalledConsumer(
      ObjectMapper objectMapper,
      RecallPushDispatcher dispatcher,
      DeadLetterQueue deadLetterQueue,
      String topic) {
    this(objectMapper, dispatcher, deadLetterQueue, topic, DispatchPerfMetrics.noop());
  }

  /** 创建带回调并发、批次耗时与抽样追踪的撤回事件监听器。 */
  public MessageRecalledConsumer(
      ObjectMapper objectMapper,
      RecallPushDispatcher dispatcher,
      DeadLetterQueue deadLetterQueue,
      String topic,
      DispatchPerfMetrics perfMetrics) {
    this.objectMapper = objectMapper;
    this.dispatcher = dispatcher;
    this.deadLetterQueue = deadLetterQueue;
    this.topic = topic;
    this.perfMetrics = perfMetrics == null ? DispatchPerfMetrics.noop() : perfMetrics;
  }

  /** 解析撤回事件并投递在线设备；坏消息与投递失败写入死信队列，投递失败也不重投。 */
  @Override
  public ConsumeConcurrentlyStatus consumeMessage(
      List<MessageExt> messages, ConsumeConcurrentlyContext context) {
    long startNanos = System.nanoTime();
    long startMs = System.currentTimeMillis();
    String sampleKey = sampleKey(messages);
    boolean trace = perfMetrics.trace().sampled(sampleKey);
    perfMetrics.callbackStart(DispatchPerfMetrics.Consumer.RECALL);
    if (trace) {
      log.info(
          "PERF_TRACE svc=dispatch phase=consume_start consumer=recall copyId={} startMs={}",
          sampleKey,
          startMs);
    }
    List<MessageRecalledEvent> events = new ArrayList<>(messages == null ? 0 : messages.size());
    List<MessageExt> validMessages = new ArrayList<>(messages == null ? 0 : messages.size());
    try {
      if (messages != null) {
        for (MessageExt message : messages) {
          try {
            events.add(objectMapper.readValue(message.getBody(), MessageRecalledEvent.class));
            validMessages.add(message);
          } catch (Exception e) {
            deadLetterQueue.record(
                topic, message.getMsgId(), "MALFORMED", e.toString(), message.getBody());
            log.warn(
                "Discard malformed MessageRecalled event: mqMessageId={}, error={}",
                message.getMsgId(),
                e.toString());
          }
        }
      }
      if (events.isEmpty()) {
        return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
      }
      try {
        dispatcher.dispatch(events);
      } catch (RuntimeException e) {
        for (MessageExt message : validMessages) {
          deadLetterQueue.record(
              topic, message.getMsgId(), "DISPATCH_FAILED", e.toString(), message.getBody());
        }
        log.warn("Recall dispatch failed: eventCount={}, error={}", events.size(), e.toString());
      }
      return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    } finally {
      long durationNanos = System.nanoTime() - startNanos;
      perfMetrics.callbackEnd(DispatchPerfMetrics.Consumer.RECALL, durationNanos, events.size());
      if (trace) {
        MessageRecalledEvent first = events.isEmpty() ? null : events.get(0);
        log.info(
            "PERF_TRACE svc=dispatch phase=consume_end consumer=recall copyId={} messageId={} seq={} startMs={} endMs={} durationMs={} received={} events={}",
            sampleKey,
            first == null ? "" : first.messageUuid(),
            first == null ? -1L : first.seq(),
            startMs,
            System.currentTimeMillis(),
            durationNanos / 1_000_000L,
            messages == null ? 0 : messages.size(),
            events.size());
      }
    }
  }

  /** 取首条 MQ 消息的 key（发布方写入 eventId）作为抽样键。 */
  private static String sampleKey(List<MessageExt> messages) {
    if (messages == null || messages.isEmpty()) {
      return "";
    }
    String keys = messages.get(0).getKeys();
    return keys == null ? "" : keys;
  }
}
