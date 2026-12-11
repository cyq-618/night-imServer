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

/** 撤回事件消费者的 RocketMQ 生命周期。与消息副本消费者使用不同的 Topic 和消费组， Broker 晚启动时按固定间隔重试订阅，避免进程退出。 */
public class MessageRecalledMqConsumer implements AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(MessageRecalledMqConsumer.class);

  private final DispatchProperties.Mq properties;
  private final MessageRecalledConsumer listener;
  private final ScheduledExecutorService starter;

  private volatile DefaultMQPushConsumer consumer;

  /** 创建撤回事件 MQ 消费者。 */
  public MessageRecalledMqConsumer(
      DispatchProperties.Mq properties, MessageRecalledConsumer listener) {
    this.properties = properties;
    this.listener = listener;
    this.starter =
        Executors.newSingleThreadScheduledExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "dispatch-recall-mq-starter");
              thread.setDaemon(true);
              return thread;
            });
  }

  /** 启动撤回消费者；失败只按固定间隔重试，避免 Broker 晚启动导致进程退出。 */
  public void start() {
    try {
      startConsumer();
    } catch (Exception e) {
      log.warn(
          "Dispatch recall MQ consumer start failed, will retry in {}ms: namesrv={}, topic={}, error={}",
          properties.retryStartIntervalMs(),
          properties.namesrvAddr(),
          properties.recallTopic(),
          e.toString());
      scheduleRetry();
    }
  }

  /** 创建并启动 PushConsumer，从最新位点开始；启动失败先清理已建实例再抛出。 */
  private synchronized void startConsumer() throws Exception {
    if (consumer != null) {
      return;
    }
    DefaultMQPushConsumer created = new DefaultMQPushConsumer(properties.recallConsumerGroup());
    try {
      created.setNamesrvAddr(properties.namesrvAddr());
      // 与消息副本一致：从最新位点开始，更早的撤回由同步补偿补齐。
      created.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
      created.setConsumeThreadMin(properties.consumeThreadMin());
      created.setConsumeThreadMax(properties.consumeThreadMax());
      created.subscribe(properties.recallTopic(), "*");
      created.registerMessageListener(listener);
      created.start();
      consumer = created;
      log.info(
          "Dispatch recall MQ consumer started: namesrv={}, topic={}, group={}",
          properties.namesrvAddr(),
          properties.recallTopic(),
          properties.recallConsumerGroup());
    } catch (Exception e) {
      try {
        created.shutdown();
      } catch (Exception shutdownFailure) {
        log.debug("Dispatch recall MQ consumer cleanup failed: {}", shutdownFailure.toString());
      }
      throw e;
    }
  }

  /** 安排一次延迟重试；调度器已停机时静默放弃。 */
  private void scheduleRetry() {
    try {
      starter.schedule(this::retry, properties.retryStartIntervalMs(), TimeUnit.MILLISECONDS);
    } catch (RejectedExecutionException e) {
      log.debug("Dispatch recall MQ consumer retry rejected, scheduler is shutting down");
    }
  }

  /** 重试启动，仍失败则继续排下一次重试。 */
  private void retry() {
    try {
      startConsumer();
    } catch (Exception e) {
      log.warn(
          "Dispatch recall MQ consumer retry failed: namesrv={}, error={}",
          properties.namesrvAddr(),
          e.toString());
      scheduleRetry();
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
        log.debug("Dispatch recall MQ consumer shutdown failed: {}", e.toString());
      }
    }
  }
}
