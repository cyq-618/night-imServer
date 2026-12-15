package com.nightim.message.message.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.common.event.MessageRecalledEvent;
import com.nightim.message.metrics.MessagePerfMetrics;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** MySQL 提交后的最佳努力发布。失败不回滚消息、不影响持久化 ACK； Broker 不可用时短暂熔断，避免大量副本逐条等待超时。 */
public class RocketMqMessageEventPublisher implements MessageEventPublisher {

  private static final Logger log = LoggerFactory.getLogger(RocketMqMessageEventPublisher.class);

  private static final long FAILURE_COOLDOWN_MS = 30_000L;
  private static final long FAILURE_LOG_INTERVAL_MS = 60_000L;

  private final MessageMqProperties properties;
  private final ObjectMapper objectMapper;
  private final MessagePerfMetrics perfMetrics;

  private volatile DefaultMQProducer producer;
  private volatile long nextStartAttemptAt;
  private volatile long lastFailureLogAt;

  /** 创建 RocketMQ 事件发布器，producer 懒启动（默认不带额外指标）。 */
  public RocketMqMessageEventPublisher(MessageMqProperties properties, ObjectMapper objectMapper) {
    this(properties, objectMapper, MessagePerfMetrics.noop());
  }

  /** 创建带发布结果指标的 RocketMQ 事件发布器，producer 懒启动。 */
  public RocketMqMessageEventPublisher(
      MessageMqProperties properties, ObjectMapper objectMapper, MessagePerfMetrics perfMetrics) {
    this.properties = properties;
    this.objectMapper = objectMapper;
    this.perfMetrics = perfMetrics == null ? MessagePerfMetrics.noop() : perfMetrics;
  }

  /** 发布消息创建事件，key 用 copyId 便于按副本追踪与去重。 */
  @Override
  public void publish(MessageCreatedEvent event) {
    send(properties.topic(), event.copyId(), event);
  }

  /** 发布撤回事件，key 用 eventId；结果由撤回同步补偿兜底。 */
  @Override
  public void publish(MessageRecalledEvent event) {
    send(properties.recallTopic(), event.eventId(), event);
  }

  /** 序列化并发送；producer 不可用直接跳过，发送失败触发熔断，由同步水位兜底。 */
  private void send(String topic, String key, Object event) {
    DefaultMQProducer current = ensureProducer();
    if (current == null) {
      perfMetrics.mqOutcome("skipped");
      return;
    }
    try {
      String body = objectMapper.writeValueAsString(event);
      Message message = new Message(topic, "", key, body.getBytes(StandardCharsets.UTF_8));
      SendResult result = current.send(message, properties.sendTimeoutMs());
      if (result != null && result.getSendStatus() == SendStatus.SEND_OK) {
        perfMetrics.mqOutcome("success");
      } else {
        perfMetrics.mqOutcome("failure");
      }
    } catch (Exception e) {
      perfMetrics.mqOutcome(isTimeout(e) ? "timeout" : "failure");
      markUnavailable(e);
    }
  }

  /** 发送超时归类为 timeout，其余异常归类为 failure。 */
  private static boolean isTimeout(Exception e) {
    String name = e.getClass().getSimpleName().toLowerCase();
    String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
    return name.contains("timeout") || message.contains("timeout");
  }

  /** 懒启动 producer；启动失败进入 30 秒冷却期，期间发布直接跳过。 */
  private DefaultMQProducer ensureProducer() {
    DefaultMQProducer current = producer;
    if (current != null) {
      return current;
    }
    if (System.currentTimeMillis() < nextStartAttemptAt) {
      return null;
    }
    synchronized (this) {
      if (producer != null) {
        return producer;
      }
      if (System.currentTimeMillis() < nextStartAttemptAt) {
        return null;
      }
      try {
        DefaultMQProducer created = new DefaultMQProducer(properties.producerGroup());
        created.setNamesrvAddr(properties.namesrvAddr());
        created.setSendMsgTimeout(properties.sendTimeoutMs());
        // 不做无界即时重试：实时分发失败由同步水位兜底。
        created.setRetryTimesWhenSendFailed(0);
        created.start();
        producer = created;
        return created;
      } catch (Exception e) {
        nextStartAttemptAt = System.currentTimeMillis() + FAILURE_COOLDOWN_MS;
        perfMetrics.mqOutcome("circuit_open");
        logFailure("RocketMQ producer start failed, message events paused", e);
        return null;
      }
    }
  }

  /** 发送失败后关闭并熔断 producer，30 秒后才允许重新启动。 */
  private void markUnavailable(Exception e) {
    synchronized (this) {
      DefaultMQProducer current = producer;
      producer = null;
      if (current != null) {
        try {
          current.shutdown();
        } catch (Exception shutdownFailure) {
          log.debug("RocketMQ producer shutdown failed: {}", shutdownFailure.toString());
        }
      }
      nextStartAttemptAt = System.currentTimeMillis() + FAILURE_COOLDOWN_MS;
    }
    perfMetrics.mqOutcome("circuit_open");
    logFailure("RocketMQ publish failed, message events paused", e);
  }

  /** 失败日志每 60 秒最多一条，避免 Broker 故障时刷屏。 */
  private void logFailure(String summary, Exception e) {
    long now = System.currentTimeMillis();
    if (now - lastFailureLogAt < FAILURE_LOG_INTERVAL_MS) {
      return;
    }
    lastFailureLogAt = now;
    log.warn(
        "{}: namesrv={}, topics={}/{}, error={}",
        summary,
        properties.namesrvAddr(),
        properties.topic(),
        properties.recallTopic(),
        e.toString());
  }

  /** 停机时关闭 producer。 */
  @PreDestroy
  public void shutdown() {
    DefaultMQProducer current = producer;
    producer = null;
    if (current != null) {
      try {
        current.shutdown();
      } catch (Exception e) {
        log.debug("RocketMQ producer shutdown failed: {}", e.toString());
      }
    }
  }
}
