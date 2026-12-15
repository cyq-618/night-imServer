package com.nightim.connect.read;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(ReadReceiptMqProperties.class)
public class ReadReceiptMqConfiguration {

  /** MQ 开启时装配 RocketMQ 已读事件发布器；配置缺失时默认开启，避免静默丢弃已读。 */
  @Bean
  @ConditionalOnProperty(
      prefix = "nightim.connect.read-receipt.mq",
      name = "enabled",
      havingValue = "true",
      matchIfMissing = true)
  public ReadReceiptPublisher rocketMqReadReceiptPublisher(ReadReceiptMqProperties properties) {
    // Connect 不加载 Web 自动配置，这里用独立 ObjectMapper，避免依赖 ObjectMapper Bean。
    return new RocketMqReadReceiptPublisher(properties, new ObjectMapper());
  }

  /** MQ 显式关闭时才装配 NOOP：只用于本地开发，避免客户端无限重试。 */
  @Bean
  @ConditionalOnProperty(
      prefix = "nightim.connect.read-receipt.mq",
      name = "enabled",
      havingValue = "false")
  public ReadReceiptPublisher noopReadReceiptPublisher() {
    return new NoopReadReceiptPublisher();
  }
}
