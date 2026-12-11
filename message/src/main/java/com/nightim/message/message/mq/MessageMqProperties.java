package com.nightim.message.message.mq;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nightim.message.mq")
public record MessageMqProperties(
    /** 是否启用 MQ。 */
    boolean enabled,
    /** NameServer 地址。 */
    String namesrvAddr,
    /** 消息创建 Topic。 */
    String topic,
    /** 消息撤回 Topic。 */
    String recallTopic,
    /** 生产者组名。 */
    String producerGroup,
    /** 发送超时毫秒数。 */
    int sendTimeoutMs,
    /** 群聊扇出分片大小。 */
    int fanoutShardSize) {

  /** 创建 MQ 配置，缺失项填充默认值。 */
  public MessageMqProperties {
    if (namesrvAddr == null || namesrvAddr.isBlank()) {
      namesrvAddr = "127.0.0.1:9876";
    }
    if (topic == null || topic.isBlank()) {
      topic = "im-message-created";
    }
    if (recallTopic == null || recallTopic.isBlank()) {
      recallTopic = "im-message-recalled";
    }
    if (producerGroup == null || producerGroup.isBlank()) {
      producerGroup = "night-im-message-producer";
    }
    if (sendTimeoutMs <= 0) {
      sendTimeoutMs = 1000;
    }
    // 分片过小会放大 MQ 消息数，过大则降低 Dispatch 的并行消费度；默认 200 是两者折中。
    if (fanoutShardSize <= 0) {
      fanoutShardSize = 200;
    }
  }
}
