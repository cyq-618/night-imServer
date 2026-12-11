package com.nightim.message.read.mq;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;

/**
 * 已读事件 MQ 消费入口：启动 PushConsumer，并按固定间隔把缓冲落库。 仅在 nightim.message.read-receipt.enabled=true 时装配；停机前会
 * flush 全部缓冲。
 */
@Configuration
@ConditionalOnProperty(
    prefix = "nightim.message.read-receipt",
    name = "enabled",
    havingValue = "true")
public class ReadReceiptMqConsumer {

  private static final Logger log = LoggerFactory.getLogger(ReadReceiptMqConsumer.class);
  private static final long RETRY_START_INTERVAL_MS = 30_000L;
  private static final long FLUSH_CHECK_INTERVAL_MS = 5_000L;
  private static final int CONSUME_BATCH_SIZE = 200;

  private final ReadReceiptMqProperties properties;
  private final MessageListenerConcurrently listener;
  private final ReadReceiptBuffer buffer;
  private final ReadReceiptFlushService flushService;
  private final ReadReceiptMetrics metrics;

  private volatile DefaultMQPushConsumer consumer;
  private ScheduledExecutorService scheduler;

  /** 创建消费者并保存缓冲、落库与指标依赖。 */
  public ReadReceiptMqConsumer(
      ReadReceiptMqProperties properties,
      MessageListenerConcurrently listener,
      ReadReceiptBuffer buffer,
      ReadReceiptFlushService flushService,
      ReadReceiptMetrics metrics) {
    this.properties = properties;
    this.listener = listener;
    this.buffer = buffer;
    this.flushService = flushService;
    this.metrics = metrics;
  }

  /** 启动定时 flush 与 MQ 消费者；消费者启动失败按 30 秒重试。 */
  @PostConstruct
  public void start() {
    scheduler =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "message-read-receipt-flush");
              thread.setDaemon(true);
              return thread;
            });
    scheduler.scheduleWithFixedDelay(
        this::flushExpired,
        FLUSH_CHECK_INTERVAL_MS,
        FLUSH_CHECK_INTERVAL_MS,
        TimeUnit.MILLISECONDS);
    scheduler.execute(this::startConsumer);
  }

  /** 启动 PushConsumer，失败时保留已创建实例稍后重试。 */
  private void startConsumer() {
    try {
      DefaultMQPushConsumer created = new DefaultMQPushConsumer(properties.consumerGroup());
      created.setNamesrvAddr(properties.namesrvAddr());
      created.setConsumeThreadMin(properties.consumeThreadMin());
      created.setConsumeThreadMax(properties.consumeThreadMax());
      created.setConsumeMessageBatchMaxSize(CONSUME_BATCH_SIZE);
      created.subscribe(properties.topic(), "*");
      created.registerMessageListener(listener);
      created.start();
      consumer = created;
      log.info(
          "Read receipt consumer started: namesrv={}, topic={}, group={}",
          properties.namesrvAddr(),
          properties.topic(),
          properties.consumerGroup());
    } catch (Exception e) {
      log.warn(
          "Read receipt consumer start failed, retry in {}ms: {}",
          RETRY_START_INTERVAL_MS,
          e.toString());
      scheduler.schedule(this::startConsumer, RETRY_START_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }
  }

  /** 取出超过攒批窗口的分组并落库，失败时放回缓冲。 */
  private void flushExpired() {
    long cutoff = System.currentTimeMillis() - properties.flushIntervalMs();
    List<ReadReceiptBuffer.Snapshot> snapshots = buffer.drainExpired(cutoff);
    if (snapshots.isEmpty()) {
      return;
    }
    try {
      flushService.flush(snapshots);
      metrics.flushSuccess();
    } catch (Exception e) {
      buffer.restore(snapshots);
      metrics.flushFailure();
      log.warn("Read receipt flush failed, restored {} groups: {}", snapshots.size(), e.toString());
    }
  }

  /** 停机：先停消费者，再落库剩余缓冲。 */
  @PreDestroy
  public void stop() {
    DefaultMQPushConsumer current = consumer;
    consumer = null;
    if (current != null) {
      try {
        current.shutdown();
      } catch (Exception e) {
        log.debug("Read receipt consumer shutdown failed: {}", e.toString());
      }
    }
    flushAll();
    if (scheduler != null) {
      scheduler.shutdownNow();
    }
  }

  /** 停机前把剩余缓冲一次性落库。 */
  private void flushAll() {
    List<ReadReceiptBuffer.Snapshot> snapshots = buffer.drainAll();
    if (snapshots.isEmpty()) {
      return;
    }
    try {
      flushService.flush(snapshots);
      metrics.flushSuccess();
    } catch (Exception e) {
      log.warn(
          "Read receipt final flush failed, {} groups lost: {}", snapshots.size(), e.toString());
      metrics.flushFailure();
    }
  }
}
