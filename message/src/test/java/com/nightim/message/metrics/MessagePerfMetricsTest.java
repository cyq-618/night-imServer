package com.nightim.message.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;

class MessagePerfMetricsTest {

  @Test
  void recordsStagesMqOutcomesTxResultsAndRejections() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    MessagePerfMetrics metrics = new MessagePerfMetrics(registry, true, 0);

    metrics.recordStage(MessagePerfMetrics.Stage.SELECT_FOR_UPDATE, 4_000_000L);
    metrics.recordStage(MessagePerfMetrics.Stage.MESSAGE_INSERT, 6_000_000L);
    metrics.mqOutcome("success");
    metrics.mqOutcome("timeout");
    metrics.mqOutcome("circuit_open");
    metrics.mqOutcome("skipped");
    metrics.mqOutcome("failure");
    metrics.txResult("committed");
    metrics.txResult("rolled_back");
    metrics.asyncRejected();

    assertThat(
            registry
                .get("nightim.message.send.stage")
                .tag("stage", "select_for_update")
                .timer()
                .count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.message.send.stage")
                .tag("stage", "message_insert")
                .timer()
                .totalTime(java.util.concurrent.TimeUnit.MILLISECONDS))
        .isEqualTo(6.0);
    for (String result :
        new String[] {"success", "timeout", "circuit_open", "skipped", "failure"}) {
      assertThat(registry.get("nightim.message.mq.publish").tag("result", result).counter().count())
          .isEqualTo(1.0);
    }
    assertThat(
            registry.get("nightim.message.tx.result").tag("result", "committed").counter().count())
        .isEqualTo(1.0);
    assertThat(
            registry
                .get("nightim.message.tx.result")
                .tag("result", "rolled_back")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(registry.get("nightim.message.async.rejected").counter().count()).isEqualTo(1.0);
  }

  @Test
  void publishesHistogramBucketsForPercentiles() {
    PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    MessagePerfMetrics metrics = new MessagePerfMetrics(registry, true, 0);

    metrics.recordStage(MessagePerfMetrics.Stage.TX_COMMIT, 8_000_000L);

    String scrape = registry.scrape();
    assertThat(scrape).contains("nightim_message_send_stage_seconds_bucket");
    assertThat(scrape).contains("stage=\"tx_commit\"");
    assertThat(scrape).contains("le=");
  }

  @Test
  void disabledMetricsDoNotRegisterOrRecord() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    MessagePerfMetrics metrics = new MessagePerfMetrics(registry, false, 0);

    metrics.recordStage(MessagePerfMetrics.Stage.SELECT_FOR_UPDATE, 1_000L);
    metrics.mqOutcome("success");
    metrics.txResult("committed");
    metrics.asyncRejected();

    assertThat(registry.getMeters()).isEmpty();
    assertThat(metrics.enabled()).isFalse();
  }
}
