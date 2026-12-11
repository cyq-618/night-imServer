package com.nightim.dispatch.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class MqBacklogMetricsTest {

  @Test
  void exposesSupplierValueAsGauge() {
    AtomicLong backlog = new AtomicLong(7);
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    new MqBacklogMetrics(backlog::get, registry);

    assertThat(registry.get("nightim.dispatch.mq.local_backlog").gauge().value()).isEqualTo(7);
  }

  @Test
  void reportsMinusOneWhenSupplierFails() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    new MqBacklogMetrics(
        () -> {
          throw new IllegalStateException("consumer down");
        },
        registry);

    assertThatCode(() -> registry.get("nightim.dispatch.mq.local_backlog").gauge().value())
        .doesNotThrowAnyException();
    assertThat(registry.get("nightim.dispatch.mq.local_backlog").gauge().value()).isEqualTo(-1);
  }
}
