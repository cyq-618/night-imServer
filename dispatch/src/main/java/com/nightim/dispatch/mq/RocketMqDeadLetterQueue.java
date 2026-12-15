package com.nightim.dispatch.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.dispatch.config.DispatchProperties;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.message.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 死信队列的 RocketMQ 实现：把消费失败的消息连同失败原因发到独立 DLQ Topic。 producer 懒启动、发送失败进入冷却期，失败只告警，绝不阻塞主消费线程或回滚已完成的投递。
 */
public class RocketMqDeadLetterQueue implements DeadLetterQueue {

  private static final Logger log = LoggerFactory.getLogger(RocketMqDeadLetterQueue.class);

  private static final long FAILURE_COOLDOWN_MS = 30_000L;

  private final DispatchProperties.Mq properties;
  private final ObjectMapper objectMapper;
  private final Map<String, String> dlqTopics;

  private volatile DefaultMQProducer producer;
  private volatile long nextStartAttemptAt;

  /** 创建 RocketMQ 死信队列发布器；DLQ Topic 按原始 Topic 映射，未知 Topic 回退为「原 Topic + -dlq」。 */
  public RocketMqDeadLetterQueue(DispatchProperties.Mq properties, ObjectMapper objectMapper) {
    this.properties = properties;
    this.objectMapper = objectMapper;
    this.dlqTopics =
        Map.of(
            properties.topic(), properties.deadLetterTopic(),
            properties.recallTopic(), properties.recallDeadLetterTopic());
  }

  /** 记录一条消费失败消息：序列化失败也仅告警；记录失败不影响主消费链路。 */
  @Override
  public void record(
      String originalTopic, String originalMsgId, String reason, String error, byte[] body) {
    try {
      boolean sent =
          send(buildDeadLetterMessage(originalTopic, originalMsgId, reason, error, body));
      if (sent) {
        log.warn(
            "Dead letter recorded: originalTopic={}, mqMessageId={}, dlqTopic={}, reason={}",
            originalTopic,
            originalMsgId,
            dlqTopicFor(originalTopic),
            reason);
      } else {
        log.warn(
            "Dead letter dropped (producer unavailable): originalTopic={}, mqMessageId={}, reason={}",
            originalTopic,
            originalMsgId,
            reason);
      }
    } catch (Exception e) {
      log.warn(
          "Dead letter serialization failed: originalTopic={}, mqMessageId={}, error={}",
          originalTopic,
          originalMsgId,
          e.toString());
    }
  }

  /** 构造死信消息（不发送），供单测验证 DLQ Topic 与正文包装。 */
  Message buildDeadLetterMessage(
      String originalTopic, String originalMsgId, String reason, String error, byte[] body)
      throws Exception {
    DeadLetterRecord record =
        new DeadLetterRecord(
            originalTopic,
            originalMsgId,
            System.currentTimeMillis(),
            reason,
            error,
            Base64.getEncoder().encodeToString(body == null ? new byte[0] : body));
    String payload = objectMapper.writeValueAsString(record);
    return new Message(
        dlqTopicFor(originalTopic), "", originalMsgId, payload.getBytes(StandardCharsets.UTF_8));
  }

  /** 按原始 Topic 解析 DLQ Topic，未知 Topic 回退为「原 Topic + -dlq」。 */
  private String dlqTopicFor(String originalTopic) {
    return dlqTopics.getOrDefault(originalTopic, originalTopic + "-dlq");
  }

  /** 懒启动 producer 并发送；返回是否真正投递成功。producer 不可用或发送失败进入冷却期。 */
  private boolean send(Message message) {
    DefaultMQProducer current = ensureProducer();
    if (current == null) {
      return false;
    }
    try {
      current.send(message, properties.deadLetterSendTimeoutMs());
      return true;
    } catch (Exception e) {
      markUnavailable(e);
      return false;
    }
  }

  /** 懒启动 producer；启动失败进入 30 秒冷却期，期间记录直接跳过。 */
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
      DefaultMQProducer created = null;
      try {
        created = new DefaultMQProducer(properties.deadLetterProducerGroup());
        created.setNamesrvAddr(properties.namesrvAddr());
        created.setSendMsgTimeout(properties.deadLetterSendTimeoutMs());
        created.setRetryTimesWhenSendFailed(0);
        created.start();
        producer = created;
        return created;
      } catch (Exception e) {
        nextStartAttemptAt = System.currentTimeMillis() + FAILURE_COOLDOWN_MS;
        log.warn(
            "Dead letter producer start failed: namesrv={}, group={}, error={}",
            properties.namesrvAddr(),
            properties.deadLetterProducerGroup(),
            e.toString());
        if (created != null) {
          try {
            created.shutdown();
          } catch (Exception shutdownFailure) {
            log.debug("Dead letter producer cleanup failed: {}", shutdownFailure.toString());
          }
        }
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
          log.debug("Dead letter producer shutdown failed: {}", shutdownFailure.toString());
        }
      }
      nextStartAttemptAt = System.currentTimeMillis() + FAILURE_COOLDOWN_MS;
    }
    log.warn(
        "Dead letter publish failed: namesrv={}, error={}", properties.namesrvAddr(), e.toString());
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
        log.debug("Dead letter producer shutdown failed: {}", e.toString());
      }
    }
  }
}
