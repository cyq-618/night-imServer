package com.nightim.dispatch.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;

class DispatchPerfMetricsTest {

  @Test
  void recordsCallbackConcurrencyBatchShardOfflineAndPushResults() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    DispatchPerfMetrics metrics = new DispatchPerfMetrics(registry, true, 0);

    double activeGauge =
        registry
            .get("nightim.dispatch.mq.callback.active")
            .tag("consumer", "message")
            .gauge()
            .value();
    assertThat(activeGauge).isZero();
    metrics.callbackStart(DispatchPerfMetrics.Consumer.MESSAGE);
    metrics.callbackStart(DispatchPerfMetrics.Consumer.MESSAGE);
    assertThat(
            registry
                .get("nightim.dispatch.mq.callback.active")
                .tag("consumer", "message")
                .gauge()
                .value())
        .isEqualTo(2);
    metrics.callbackEnd(DispatchPerfMetrics.Consumer.MESSAGE, 5_000_000L, 3);
    assertThat(
            registry
                .get("nightim.dispatch.mq.callback.active")
                .tag("consumer", "message")
                .gauge()
                .value())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.dispatch.mq.consume.callback.duration")
                .tag("consumer", "message")
                .timer()
                .count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.dispatch.mq.consume.batch.events")
                .tag("consumer", "message")
                .summary()
                .totalAmount())
        .isEqualTo(3.0);
    assertThat(
            registry
                .get("nightim.dispatch.mq.consume.events")
                .tag("consumer", "message")
                .counter()
                .count())
        .isEqualTo(3.0);

    metrics.shard("message", 9_000_000L, 9, 35, 35, 9);
    assertThat(registry.get("nightim.dispatch.shard.duration").tag("op", "message").timer().count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.dispatch.shard.online.devices")
                .tag("op", "message")
                .summary()
                .totalAmount())
        .isEqualTo(9.0);
    assertThat(
            registry
                .get("nightim.dispatch.shard.registry.devices")
                .tag("op", "message")
                .summary()
                .totalAmount())
        .isEqualTo(35.0);
    assertThat(
            registry
                .get("nightim.dispatch.shard.offline.devices")
                .tag("op", "message")
                .summary()
                .totalAmount())
        .isEqualTo(35.0);

    metrics.offlineWrite(1_000_000L);
    metrics.pushTarget("message", "delivered", 2);
    metrics.pushTarget("recall", "failed", 1);

    assertThat(registry.get("nightim.dispatch.offline.write.duration").timer().count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.dispatch.grpc.push.targets")
                .tags("op", "message", "status", "delivered")
                .counter()
                .count())
        .isEqualTo(2.0);
    assertThat(
            registry
                .get("nightim.dispatch.grpc.push.targets")
                .tags("op", "recall", "status", "failed")
                .counter()
                .count())
        .isEqualTo(1.0);
  }

  @Test
  void exposesHistogramBucketsForPercentiles() {
    PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    DispatchPerfMetrics metrics = new DispatchPerfMetrics(registry, true, 0);

    metrics.callbackStart(DispatchPerfMetrics.Consumer.RECALL);
    metrics.callbackEnd(DispatchPerfMetrics.Consumer.RECALL, 4_000_000L, 1);
    metrics.shard("recall", 3_000_000L, 2, 0, 0, 2);
    metrics.offlineWrite(2_000_000L);

    String scrape = registry.scrape();
    assertThat(scrape).contains("nightim_dispatch_mq_consume_callback_duration_seconds_bucket");
    assertThat(scrape).contains("nightim_dispatch_shard_duration_seconds_bucket");
    assertThat(scrape).contains("nightim_dispatch_offline_write_duration_seconds_bucket");
    assertThat(scrape).contains("le=");
  }

  @Test
  void offlineBatchRecordsTotalDurationAndUnknownWritesSubset() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    DispatchPerfMetrics metrics = new DispatchPerfMetrics(registry, true, 0);

    metrics.offlineBatch(12_000_000L, 3);
    metrics.offlineBatch(4_000_000L, 0);

    assertThat(registry.get("nightim.dispatch.offline.batch.duration").timer().count())
        .isEqualTo(2);
    assertThat(registry.get("nightim.dispatch.offline.write.unknown").counter().count())
        .isEqualTo(3.0);
  }

  @Test
  void disabledMetricsDoNotRegisterMeters() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    DispatchPerfMetrics metrics = new DispatchPerfMetrics(registry, false, 0);

    metrics.callbackStart(DispatchPerfMetrics.Consumer.MESSAGE);
    metrics.callbackEnd(DispatchPerfMetrics.Consumer.MESSAGE, 1_000L, 1);
    metrics.shard("message", 1_000L, 1, 1, 1, 1);
    metrics.offlineWrite(1_000L);
    metrics.pushTarget("message", "delivered", 1);

    assertThat(registry.getMeters()).isEmpty();
  }
}
