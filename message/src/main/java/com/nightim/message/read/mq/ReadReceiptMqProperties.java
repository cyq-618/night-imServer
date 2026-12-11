package com.nightim.message.read.mq;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nightim.message.read-receipt")
public record ReadReceiptMqProperties(
    /** 是否消费已读事件；关闭时不创建消费者。 */
    boolean enabled,
    /** NameServer 地址。 */
    String namesrvAddr,
    /** 已读事件 Topic。 */
    String topic,
    /** 消费组名。 */
    String consumerGroup,
    /** 消费线程下限。 */
    int consumeThreadMin,
    /** 消费线程上限。 */
    int consumeThreadMax,
    /** 攒批最长等待毫秒数。 */
    long flushIntervalMs,
    /** 单次落库最多事件数。 */
    int flushMaxEvents,
    /** 进程内缓冲上限，超过后丢弃并告警。 */
    int bufferMaxEvents) {

  /** 创建配置并补默认值。 */
  public ReadReceiptMqProperties {
    if (namesrvAddr == null || namesrvAddr.isBlank()) {
      namesrvAddr = "127.0.0.1:9876";
    }
    if (topic == null || topic.isBlank()) {
      topic = "im-read-receipt";
    }
    if (consumerGroup == null || consumerGroup.isBlank()) {
      consumerGroup = "night-im-message-read-receipt";
    }
    if (consumeThreadMin <= 0) {
      consumeThreadMin = 4;
    }
    if (consumeThreadMax < consumeThreadMin) {
      consumeThreadMax = Math.max(consumeThreadMin, 8);
    }
    if (flushIntervalMs <= 0) {
      flushIntervalMs = 60_000L;
    }
    if (flushMaxEvents <= 0) {
      flushMaxEvents = 500;
    }
    if (bufferMaxEvents <= 0) {
      bufferMaxEvents = 10_000;
    }
  }
}
