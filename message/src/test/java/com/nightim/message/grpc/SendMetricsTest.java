package com.nightim.message.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.message.message.dto.SendAckStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SendMetricsTest {

  @Test
  void registersTotalByStatusAndDuration() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    SendMetrics metrics = new SendMetrics(registry);

    metrics.record(SendAckStatus.OK, Duration.ofMillis(5));
    metrics.record(SendAckStatus.REJECTED, Duration.ofMillis(2));
    metrics.internalError(Duration.ofMillis(1));

    assertThat(registry.get("nightim.message.send.total").tag("status", "ok").counter().count())
        .isEqualTo(1.0);
    assertThat(
            registry.get("nightim.message.send.total").tag("status", "rejected").counter().count())
        .isEqualTo(1.0);
    assertThat(
            registry
                .get("nightim.message.send.total")
                .tag("status", "internal_error")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(registry.get("nightim.message.send.duration").timer().count()).isEqualTo(3);
    assertThat(
            registry.get("nightim.message.send.duration").timer().totalTime(TimeUnit.MILLISECONDS))
        .isEqualTo(8.0);
  }
}
