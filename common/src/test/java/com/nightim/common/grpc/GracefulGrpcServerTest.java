package com.nightim.common.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.grpc.Server;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class GracefulGrpcServerTest {

  @Test
  void waitsForTerminationBeforeForceStop() throws Exception {
    Server server = mock(Server.class);
    when(server.awaitTermination(5, TimeUnit.SECONDS)).thenReturn(true);

    new GracefulGrpcServer(server, 5).close();

    verify(server).shutdown();
    verify(server).awaitTermination(5, TimeUnit.SECONDS);
    verify(server, never()).shutdownNow();
  }

  @Test
  void forcesStopWhenTimeoutExpires() throws Exception {
    Server server = mock(Server.class);
    when(server.awaitTermination(5, TimeUnit.SECONDS)).thenReturn(false);

    new GracefulGrpcServer(server, 5).close();

    verify(server).shutdownNow();
  }

  @Test
  void exposesUnderlyingServer() {
    Server server = mock(Server.class);
    when(server.getPort()).thenReturn(9090);

    assertThat(new GracefulGrpcServer(server, 5).port()).isEqualTo(9090);
  }
}
