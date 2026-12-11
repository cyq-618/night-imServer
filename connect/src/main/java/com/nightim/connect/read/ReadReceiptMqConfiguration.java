package com.nightim.connect.read;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(ReadReceiptMqProperties.class)
public class ReadReceiptMqConfiguration {

  /** MQ 开启时装配 RocketMQ 已读事件发布器。 */
  @Bean
  @ConditionalOnProperty(
      prefix = "nightim.connect.read-receipt.mq",
      name = "enabled",
      havingValue = "true")
  public ReadReceiptPublisher rocketMqReadReceiptPublisher(ReadReceiptMqProperties properties) {
    // Connect 不加载 Web 自动配置，这里用独立 ObjectMapper，避免依赖 ObjectMapper Bean。
    return new RocketMqReadReceiptPublisher(properties, new ObjectMapper());
  }

  /** MQ 关闭时直接确认并丢弃：只用于本地开发，避免客户端无限重试。 */
  @Bean
  @ConditionalOnProperty(
      prefix = "nightim.connect.read-receipt.mq",
      name = "enabled",
      havingValue = "false",
      matchIfMissing = true)
  public ReadReceiptPublisher noopReadReceiptPublisher() {
    return new NoopReadReceiptPublisher();
  }
}
