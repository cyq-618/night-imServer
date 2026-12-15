package com.nightim.message.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Message 性能观测指标装配；开关与抽样率可在 yml/env 配置。 */
@Configuration
public class MessageMetricsConfiguration {

  /** 创建 Message 链路指标与抽样追踪器。 */
  @Bean
  public MessagePerfMetrics messagePerfMetrics(
      MeterRegistry meterRegistry,
      @Value("${nightim.observability.metrics-enabled:true}") boolean metricsEnabled,
      @Value("${nightim.observability.trace-sample-permille:0}") int traceSamplePermille) {
    return new MessagePerfMetrics(meterRegistry, metricsEnabled, traceSamplePermille);
  }
}
