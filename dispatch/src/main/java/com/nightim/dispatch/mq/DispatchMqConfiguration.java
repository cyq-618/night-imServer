package com.nightim.dispatch.mq;

import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.metrics.MqBacklogMetrics;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class DispatchMqConfiguration {

  /** 创建消息创建事件 MQ 消费者。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  @ConditionalOnProperty(prefix = "nightim.dispatch.mq", name = "enabled", havingValue = "true")
  public MessageCreatedMqConsumer messageCreatedMqConsumer(
      DispatchProperties properties, MessageCreatedConsumer listener) {
    return new MessageCreatedMqConsumer(properties.mq(), listener);
  }

  /** 创建消息撤回事件 MQ 消费者。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  @ConditionalOnProperty(prefix = "nightim.dispatch.mq", name = "enabled", havingValue = "true")
  public MessageRecalledMqConsumer messageRecalledMqConsumer(
      DispatchProperties properties, MessageRecalledConsumer listener) {
    return new MessageRecalledMqConsumer(properties.mq(), listener);
  }

  /** 创建 MQ 本地积压指标。 */
  @Bean
  @ConditionalOnProperty(prefix = "nightim.dispatch.mq", name = "enabled", havingValue = "true")
  public MqBacklogMetrics mqBacklogMetrics(
      MessageCreatedMqConsumer consumer, PrometheusMeterRegistry registry) {
    return new MqBacklogMetrics(consumer::localBacklog, registry);
  }
}
