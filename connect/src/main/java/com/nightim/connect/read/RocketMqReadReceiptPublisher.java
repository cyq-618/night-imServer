package com.nightim.connect.read;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.event.ReadReceiptEvent;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.MessageQueueSelector;
import org.apache.rocketmq.client.producer.SendCallback;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.common.message.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * RocketMQ 已读事件发布器：按 tenantId:senderId 选择队列，异步发送，不阻塞 Netty EventLoop。
 * 发送失败时整批失败，由客户端重试；服务端不落库任何幂等占位。
 */
public class RocketMqReadReceiptPublisher implements ReadReceiptPublisher {

  private static final Logger log = LoggerFactory.getLogger(RocketMqReadReceiptPublisher.class);
  private static final long FAILURE_COOLDOWN_MS = 30_000L;
  private static final long FAILURE_LOG_INTERVAL_MS = 60_000L;
  private static final MessageQueueSelector SENDER_SELECTOR =
      (queues, message, key) -> queues.get(Math.floorMod(key.hashCode(), queues.size()));

  private final ReadReceiptMqProperties properties;
  private final ObjectMapper objectMapper;

  private volatile DefaultMQProducer producer;
  private volatile long nextStartAttemptAt;
  private volatile long lastFailureLogAt;

  /** 创建已读事件发布器，producer 懒启动。 */
  public RocketMqReadReceiptPublisher(
      ReadReceiptMqProperties properties, ObjectMapper objectMapper) {
    this.properties = properties;
    this.objectMapper = objectMapper;
  }

  /** 逐条异步发送；全部回调结束后再完成 future，任一条失败则整批失败。 */
  @Override
  public CompletableFuture<Integer> publish(List<ReadReceiptEvent> events) {
    DefaultMQProducer current = ensureProducer();
    if (current == null) {
      return CompletableFuture.failedFuture(
          new IllegalStateException("RocketMQ producer unavailable"));
    }
    List<CompletableFuture<Void>> sends = new ArrayList<>(events.size());
    for (ReadReceiptEvent event : events) {
      CompletableFuture<Void> send = new CompletableFuture<>();
      sends.add(send);
      try {
        String key = event.tenantId() + ":" + event.senderId();
        Message message =
            new Message(properties.topic(), "", key, objectMapper.writeValueAsBytes(event));
        current.send(
            message,
            SENDER_SELECTOR,
            key,
            new SendCallback() {
              /** 单条投递成功。 */
              @Override
              public void onSuccess(SendResult result) {
                send.complete(null);
              }

              /** 单条投递失败：熔断 producer 并让整批失败。 */
              @Override
              public void onException(Throwable error) {
                markUnavailable(error);
                send.completeExceptionally(error);
              }
            },
            properties.sendTimeoutMs());
      } catch (Exception e) {
        markUnavailable(e);
        send.completeExceptionally(e);
      }
    }
    return CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new))
        .thenApply(ignored -> events.size());
  }

  /** 懒启动 producer；启动失败进入 30 秒冷却期，期间直接失败让客户端重试。 */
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
        // 客户端会重发未 ACK 的已读项，producer 不做同步重试。
        created.setRetryTimesWhenSendFailed(0);
        created.start();
        producer = created;
        return created;
      } catch (Exception e) {
        nextStartAttemptAt = System.currentTimeMillis() + FAILURE_COOLDOWN_MS;
        logFailure("RocketMQ read receipt producer start failed", e);
        return null;
      }
    }
  }

  /** 发送失败后关闭 producer 并熔断 30 秒，避免每条已读都等待超时。 */
  private void markUnavailable(Throwable error) {
    synchronized (this) {
      DefaultMQProducer current = producer;
      producer = null;
      if (current != null) {
        try {
          current.shutdown();
        } catch (Exception shutdownFailure) {
          log.debug(
              "RocketMQ read receipt producer shutdown failed: {}", shutdownFailure.toString());
        }
      }
      nextStartAttemptAt = System.currentTimeMillis() + FAILURE_COOLDOWN_MS;
    }
    logFailure("RocketMQ read receipt publish failed", error);
  }

  /** 失败日志每 60 秒最多一条，避免 Broker 故障时刷屏。 */
  private void logFailure(String summary, Throwable error) {
    long now = System.currentTimeMillis();
    if (now - lastFailureLogAt < FAILURE_LOG_INTERVAL_MS) {
      return;
    }
    lastFailureLogAt = now;
    log.warn(
        "{}: namesrv={}, topic={}, error={}",
        summary,
        properties.namesrvAddr(),
        properties.topic(),
        error.toString());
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
        log.debug("RocketMQ read receipt producer shutdown failed: {}", e.toString());
      }
    }
  }
}
