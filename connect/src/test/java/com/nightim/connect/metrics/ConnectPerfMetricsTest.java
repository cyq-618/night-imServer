package com.nightim.connect.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;

class ConnectPerfMetricsTest {

  @Test
  void recordsForwardGrpcWriteAndPushRequestMetrics() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    ConnectPerfMetrics metrics = new ConnectPerfMetrics(registry, true, 0);

    metrics.receivedToForward(4_000_000L);
    metrics.grpcDuration(true, 6_000_000L);
    metrics.grpcDuration(false, 8_000_000L);
    metrics.writeWait(ConnectPerfMetrics.WriteKind.ACK, 2_000_000L);
    metrics.writeOut(ConnectPerfMetrics.WriteKind.ACK, true, 3_000_000L);
    metrics.writeWait(ConnectPerfMetrics.WriteKind.PUSH, 1_000_000L);
    metrics.writeOut(ConnectPerfMetrics.WriteKind.PUSH, false, 5_000_000L);
    metrics.pushRequest(false, 7_000_000L);
    metrics.pushRequest(true, 2_000_000L);

    assertThat(registry.get("nightim.connect.frame.received_to_forward").timer().count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.connect.message.grpc.duration")
                .tag("result", "ok")
                .timer()
                .count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.connect.message.grpc.duration")
                .tag("result", "error")
                .timer()
                .count())
        .isEqualTo(1);
    assertThat(registry.get("nightim.connect.ws.write.wait").tag("kind", "ack").timer().count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.connect.ws.write.out")
                .tags("kind", "ack", "result", "ok")
                .timer()
                .count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.connect.ws.write.out")
                .tags("kind", "push", "result", "fail")
                .timer()
                .count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.connect.push.request.duration")
                .tag("misrouted", "false")
                .timer()
                .count())
        .isEqualTo(1);
  }

  @Test
  void exposesHistogramBucketsForPercentiles() {
    PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    ConnectPerfMetrics metrics = new ConnectPerfMetrics(registry, true, 0);

    metrics.receivedToForward(5_000_000L);
    metrics.grpcDuration(true, 5_000_000L);
    metrics.writeWait(ConnectPerfMetrics.WriteKind.ACK, 5_000_000L);
    metrics.writeOut(ConnectPerfMetrics.WriteKind.ACK, true, 5_000_000L);
    metrics.pushRequest(false, 5_000_000L);

    String scrape = registry.scrape();
    assertThat(scrape).contains("nightim_connect_frame_received_to_forward_seconds_bucket");
    assertThat(scrape).contains("nightim_connect_message_grpc_duration_seconds_bucket");
    assertThat(scrape).contains("nightim_connect_ws_write_wait_seconds_bucket");
    assertThat(scrape).contains("nightim_connect_ws_write_out_seconds_bucket");
    assertThat(scrape).contains("nightim_connect_push_request_duration_seconds_bucket");
    assertThat(scrape).contains("le=");
  }

  @Test
  void disabledMetricsDoNotRegisterMeters() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    ConnectPerfMetrics metrics = new ConnectPerfMetrics(registry, false, 0);

    metrics.receivedToForward(1_000L);
    metrics.grpcDuration(true, 1_000L);
    metrics.writeWait("ack", 1_000L);
    metrics.writeOut("ack", true, 1_000L);
    metrics.pushRequest(false, 1_000L);

    assertThat(registry.getMeters()).isEmpty();
  }
}
