package com.nightim.connect.netty;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.connect.metrics.ConnectPerfMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

class WsWriteTraceHandlerTest {

  @Test
  void recordsWaitAndOutTimeForMarkedBusinessWrites() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    ConnectPerfMetrics metrics = new ConnectPerfMetrics(registry, true, 0);
    EmbeddedChannel channel = new EmbeddedChannel(new WsWriteTraceHandler(metrics));

    WsWriteTrace.mark(channel, ConnectPerfMetrics.WriteKind.ACK);
    channel.writeAndFlush(Unpooled.buffer().writeByte(1)).syncUninterruptibly();
    channel.runPendingTasks();

    assertThat(registry.get("nightim.connect.ws.write.wait").tag("kind", "ack").timer().count())
        .isEqualTo(1);
    assertThat(
            registry
                .get("nightim.connect.ws.write.out")
                .tags("kind", "ack", "result", "ok")
                .timer()
                .count())
        .isEqualTo(1);
    channel.finishAndReleaseAll();
  }

  @Test
  void ignoresUnmarkedFramesSuchAsHandshakeResponses() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    ConnectPerfMetrics metrics = new ConnectPerfMetrics(registry, true, 0);
    EmbeddedChannel channel = new EmbeddedChannel(new WsWriteTraceHandler(metrics));

    channel.writeAndFlush(Unpooled.buffer().writeByte(2)).syncUninterruptibly();
    channel.runPendingTasks();

    assertThat(registry.get("nightim.connect.ws.write.wait").tag("kind", "ack").timer().count())
        .isZero();
    assertThat(
            registry
                .get("nightim.connect.ws.write.out")
                .tags("kind", "ack", "result", "ok")
                .timer()
                .count())
        .isZero();
    channel.finishAndReleaseAll();
  }
}
