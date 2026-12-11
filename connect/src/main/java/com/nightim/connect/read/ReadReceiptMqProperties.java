package com.nightim.connect.read;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nightim.connect.read-receipt.mq")
public record ReadReceiptMqProperties(
    /** 是否启用已读 MQ 投递。 */
    boolean enabled,
    /** NameServer 地址。 */
    String namesrvAddr,
    /** 已读事件 Topic。 */
    String topic,
    /** 生产者组名。 */
    String producerGroup,
    /** 发送超时毫秒数。 */
    int sendTimeoutMs) {

  /** 创建配置并补默认值。 */
  public ReadReceiptMqProperties {
    if (namesrvAddr == null || namesrvAddr.isBlank()) {
      namesrvAddr = "127.0.0.1:9876";
    }
    if (topic == null || topic.isBlank()) {
      topic = "im-read-receipt";
    }
    if (producerGroup == null || producerGroup.isBlank()) {
      producerGroup = "night-im-connect-read-receipt-producer";
    }
    if (sendTimeoutMs <= 0) {
      sendTimeoutMs = 1000;
    }
  }
}
