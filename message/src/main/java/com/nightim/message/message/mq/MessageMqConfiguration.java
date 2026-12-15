package com.nightim.message.message.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.message.metrics.MessagePerfMetrics;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(MessageMqProperties.class)
public class MessageMqConfiguration {

  /** 启用 MQ 时装配 RocketMQ 事件发布器。 */
  @Bean
  @ConditionalOnProperty(prefix = "nightim.message.mq", name = "enabled", havingValue = "true")
  public MessageEventPublisher rocketMqMessageEventPublisher(
      MessageMqProperties properties, ObjectMapper objectMapper, MessagePerfMetrics perfMetrics) {
    return new RocketMqMessageEventPublisher(properties, objectMapper, perfMetrics);
  }

  /** MQ 关闭时装配空实现发布器。 */
  @Bean
  @ConditionalOnProperty(
      prefix = "nightim.message.mq",
      name = "enabled",
      havingValue = "false",
      matchIfMissing = true)
  public MessageEventPublisher noopMessageEventPublisher() {
    return new NoopMessageEventPublisher();
  }
}
