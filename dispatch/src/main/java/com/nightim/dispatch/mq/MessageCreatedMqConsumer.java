package com.nightim.dispatch.mq;

import com.nightim.dispatch.config.DispatchProperties;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** RocketMQ PushConsumer 生命周期。Broker 启动晚于 Dispatch 时不让进程退出， 按固定间隔重试订阅；订阅成功后客户端自身负责重连。 */
public class MessageCreatedMqConsumer implements AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(MessageCreatedMqConsumer.class);

  private final DispatchProperties.Mq properties;
  private final MessageCreatedConsumer listener;
  private final ScheduledExecutorService starter;

  private volatile DefaultMQPushConsumer consumer;

  /** 创建消息创建事件 MQ 消费者。 */
  public MessageCreatedMqConsumer(
      DispatchProperties.Mq properties, MessageCreatedConsumer listener) {
    this.properties = properties;
    this.listener = listener;
    this.starter =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "dispatch-mq-starter");
              thread.setDaemon(true);
              return thread;
            });
  }

  /** 启动消费者；失败只按固定间隔重试，不让 Broker 晚启动导致进程退出。 */
  public void start() {
    try {
      startConsumer();
    } catch (Exception e) {
      log.warn(
          "Dispatch MQ consumer start failed, will retry in {}ms: namesrv={}, topic={}, error={}",
          properties.retryStartIntervalMs(),
          properties.namesrvAddr(),
          properties.topic(),
          e.toString());
      scheduleRetry();
    }
  }

  /** 创建并启动 PushConsumer，从最新位点开始；启动失败先清理已建实例再抛出。 */
  private synchronized void startConsumer() throws Exception {
    if (consumer != null) {
      return;
    }
    DefaultMQPushConsumer created = new DefaultMQPushConsumer(properties.consumerGroup());
    try {
      created.setNamesrvAddr(properties.namesrvAddr());
      // 首次启动从最新位点开始：更早的实时事件由设备同步水位兜底，不补历史推送。
      created.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
      created.setConsumeThreadMin(properties.effectiveMessageConsumeThreadMin());
      created.setConsumeThreadMax(properties.effectiveMessageConsumeThreadMax());
      created.subscribe(properties.topic(), "*");
      created.registerMessageListener(listener);
      created.start();
      consumer = created;
      log.info(
          "Dispatch MQ consumer started: namesrv={}, topic={}, group={}",
          properties.namesrvAddr(),
          properties.topic(),
          properties.consumerGroup());
    } catch (Exception e) {
      try {
        created.shutdown();
      } catch (Exception shutdownFailure) {
        log.debug("Dispatch MQ consumer cleanup failed: {}", shutdownFailure.toString());
      }
      throw e;
    }
  }

  /** 安排一次延迟重试；调度器已停机时静默放弃。 */
  private void scheduleRetry() {
    try {
      starter.schedule(this::retry, properties.retryStartIntervalMs(), TimeUnit.MILLISECONDS);
    } catch (RejectedExecutionException e) {
      log.debug("Dispatch MQ consumer retry rejected, scheduler is shutting down");
    }
  }

  /** 重试启动，仍失败则继续排下一次重试。 */
  private void retry() {
    try {
      startConsumer();
    } catch (Exception e) {
      log.warn(
          "Dispatch MQ consumer retry failed: namesrv={}, error={}",
          properties.namesrvAddr(),
          e.toString());
      scheduleRetry();
    }
  }

  /** 本地待消费消息数：已拉到客户端、尚未交给业务线程的消息量。 不是 Broker 位点差，但能反映消费停滞；消费者未启动时返回 -1。 */
  public long localBacklog() {
    DefaultMQPushConsumer current = consumer;
    if (current == null) {
      return -1;
    }
    try {
      return current
          .getDefaultMQPushConsumerImpl()
          .getRebalanceImpl()
          .getProcessQueueTable()
          .values()
          .stream()
          .mapToLong(queue -> queue.getMsgCount().get())
          .sum();
    } catch (RuntimeException e) {
      return -1;
    }
  }

  @Override
  /** 停机：停止重试调度并关闭消费者。 */
  public synchronized void close() {
    starter.shutdownNow();
    DefaultMQPushConsumer current = consumer;
    consumer = null;
    if (current != null) {
      try {
        current.shutdown();
      } catch (Exception e) {
        log.debug("Dispatch MQ consumer shutdown failed: {}", e.toString());
      }
    }
  }
}
