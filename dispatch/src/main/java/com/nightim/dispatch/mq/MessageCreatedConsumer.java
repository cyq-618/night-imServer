package com.nightim.dispatch.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.dispatch.metrics.DispatchPerfMetrics;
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
 * <p>始终返回 CONSUME_SUCCESS：实时推送是尽力而为，失败由设备同步水位兜底； 若返回重投会在节点短暂故障时放大重复推送。反序列化失败与投递异常都会写入死信队列供人工检查。
 */
public class MessageCreatedConsumer implements MessageListenerConcurrently {

  private static final Logger log = LoggerFactory.getLogger(MessageCreatedConsumer.class);

  private final ObjectMapper objectMapper;
  private final PushDispatcher dispatcher;
  private final PushBatchMetrics metrics;
  private final DeadLetterQueue deadLetterQueue;
  private final String topic;
  private final DispatchPerfMetrics perfMetrics;

  /** 创建消息创建事件监听器（默认不带回调阶段指标）。 */
  public MessageCreatedConsumer(
      ObjectMapper objectMapper,
      PushDispatcher dispatcher,
      PushBatchMetrics metrics,
      DeadLetterQueue deadLetterQueue,
      String topic) {
    this(objectMapper, dispatcher, metrics, deadLetterQueue, topic, DispatchPerfMetrics.noop());
  }

  /** 创建带回调并发、批次耗时与抽样追踪的消息创建事件监听器。 */
  public MessageCreatedConsumer(
      ObjectMapper objectMapper,
      PushDispatcher dispatcher,
      PushBatchMetrics metrics,
      DeadLetterQueue deadLetterQueue,
      String topic,
      DispatchPerfMetrics perfMetrics) {
    this.objectMapper = objectMapper;
    this.dispatcher = dispatcher;
    this.metrics = metrics;
    this.deadLetterQueue = deadLetterQueue;
    this.topic = topic;
    this.perfMetrics = perfMetrics == null ? DispatchPerfMetrics.noop() : perfMetrics;
  }

  /** 解析一批 MQ 事件并交给 Dispatch 统一投递；坏消息与投递失败写入死信队列，处理失败也不重投，避免重复推送放大。 */
  @Override
  public ConsumeConcurrentlyStatus consumeMessage(
      List<MessageExt> messages, ConsumeConcurrentlyContext context) {
    long startNanos = System.nanoTime();
    long startMs = System.currentTimeMillis();
    String sampleKey = sampleKey(messages);
    boolean trace = perfMetrics.trace().sampled(sampleKey);
    perfMetrics.callbackStart(DispatchPerfMetrics.Consumer.MESSAGE);
    if (trace) {
      log.info(
          "PERF_TRACE svc=dispatch phase=consume_start consumer=message copyId={} startMs={}",
          sampleKey,
          startMs);
    }
    List<MessageCreatedEvent> events = new ArrayList<>(messages == null ? 0 : messages.size());
    List<MessageExt> validMessages = new ArrayList<>(messages == null ? 0 : messages.size());
    try {
      if (messages != null) {
        for (MessageExt message : messages) {
          try {
            events.add(objectMapper.readValue(message.getBody(), MessageCreatedEvent.class));
            validMessages.add(message);
          } catch (Exception e) {
            deadLetterQueue.record(
                topic, message.getMsgId(), "MALFORMED", e.toString(), message.getBody());
            log.warn(
                "Discard malformed MessageCreated event: mqMessageId={}, error={}",
                message.getMsgId(),
                e.toString());
          }
        }
      }
      if (events.isEmpty()) {
        return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
      }
      try {
        metrics.record(dispatcher.dispatch(events));
      } catch (RuntimeException e) {
        metrics.batchFailed();
        // 不重投：本批已做进程内去重，重投也只会被当作重复；可靠性由同步补齐，失败消息进死信队列。
        for (MessageExt message : validMessages) {
          deadLetterQueue.record(
              topic, message.getMsgId(), "DISPATCH_FAILED", e.toString(), message.getBody());
        }
        log.warn("Dispatch batch failed: eventCount={}, error={}", events.size(), e.toString());
      }
      return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    } finally {
      long durationNanos = System.nanoTime() - startNanos;
      perfMetrics.callbackEnd(DispatchPerfMetrics.Consumer.MESSAGE, durationNanos, events.size());
      if (trace) {
        MessageCreatedEvent first = events.isEmpty() ? null : events.get(0);
        log.info(
            "PERF_TRACE svc=dispatch phase=consume_end consumer=message copyId={} messageId={} seq={} startMs={} endMs={} durationMs={} received={} events={}",
            sampleKey,
            first == null ? "" : Long.toString(first.messageId()),
            first == null ? -1L : first.seq(),
            startMs,
            System.currentTimeMillis(),
            durationNanos / 1_000_000L,
            messages == null ? 0 : messages.size(),
            events.size());
      }
    }
  }

  /** 取首条 MQ 消息的 key（发布方写入 copyId）作为抽样键。 */
  private static String sampleKey(List<MessageExt> messages) {
    if (messages == null || messages.isEmpty()) {
      return "";
    }
    String keys = messages.get(0).getKeys();
    return keys == null ? "" : keys;
  }
}
