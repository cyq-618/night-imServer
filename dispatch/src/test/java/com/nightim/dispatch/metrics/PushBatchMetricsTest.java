package com.nightim.dispatch.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.dispatch.push.PushDispatcher;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class PushBatchMetricsTest {

  @Test
  void recordsDispatchSummaryAsCounters() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    PushBatchMetrics metrics = new PushBatchMetrics(registry);

    metrics.record(new PushDispatcher.DispatchSummary(3, 1, 0, 0, 0, 2, 1, 1, 0, 0, 1, 0, 0));

    assertThat(registry.get("nightim.dispatch.push.batches").counter().count()).isEqualTo(1);
    assertThat(registry.get("nightim.dispatch.push.events").counter().count()).isEqualTo(3);
    assertThat(registry.get("nightim.dispatch.push.targets").counter().count()).isEqualTo(2);
    assertThat(
            registry
                .get("nightim.dispatch.push.results")
                .tag("status", "delivered")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.dispatch.push.results")
                .tag("status", "not_connected")
                .counter()
                .count())
        .isEqualTo(1);
    assertThat(registry.get("nightim.dispatch.offline").tag("result", "saved").counter().count())
        .isEqualTo(1);
  }

  @Test
  void failedBatchStillCountsBatch() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    PushBatchMetrics metrics = new PushBatchMetrics(registry);

    metrics.batchFailed();

    assertThat(registry.get("nightim.dispatch.push.batches").counter().count()).isEqualTo(1);
  }
}
