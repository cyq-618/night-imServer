package com.nightim.dispatch.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DispatchMetricsTest {

  private final DispatchMetrics metrics = new DispatchMetrics();

  @Test
  void accumulatesTotalsAndDrainsIntervalDelta() {
    metrics.offlineWriteSucceeded();
    metrics.offlineWriteFailed();
    metrics.ackRequested(3);
    metrics.ackRemoved(2);
    metrics.ackFailed();

    DispatchMetrics.Snapshot first = metrics.drainDelta();
    assertThat(first.offlineWriteSuccess()).isEqualTo(1);
    assertThat(first.offlineWriteFailure()).isEqualTo(1);
    assertThat(first.ackRequests()).isEqualTo(1);
    assertThat(first.ackItems()).isEqualTo(3);
    assertThat(first.ackRemoved()).isEqualTo(2);
    assertThat(first.ackFailures()).isEqualTo(1);

    assertThat(metrics.drainDelta().hasActivity()).isFalse();
    DispatchMetrics.Snapshot total = metrics.snapshot();
    assertThat(total.offlineWriteSuccess()).isEqualTo(1);
    assertThat(total.ackItems()).isEqualTo(3);
  }

  @Test
  void idleMetricsHaveNoActivity() {
    assertThat(metrics.snapshot().hasActivity()).isFalse();
    assertThat(metrics.drainDelta().hasActivity()).isFalse();
  }
}
