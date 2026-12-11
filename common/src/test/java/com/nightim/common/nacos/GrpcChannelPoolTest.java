package com.nightim.common.nacos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.grpc.ManagedChannel;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class GrpcChannelPoolTest {

  @Test
  void fallsBackToConfiguredAddressWhenDiscoveryIsEmpty() {
    AtomicReference<String> created = new AtomicReference<>();
    try (GrpcChannelPool pool =
        new GrpcChannelPool(
            "night-im-message",
            name -> List.of(),
            "10.0.0.1",
            9090,
            (host, port) -> {
              created.set(host + ":" + port);
              return mockChannel();
            })) {
      assertNotNull(pool.channel());
    }
    assertEquals("10.0.0.1:9090", created.get());
  }

  @Test
  void roundRobinsDiscoveredInstancesAndCachesChannels() {
    List<String> created = new CopyOnWriteArrayList<>();
    ServiceInstanceSelector selector =
        name ->
            List.of(
                new ServiceInstance("a", "10.0.0.2", 9090, Map.of()),
                new ServiceInstance("b", "10.0.0.3", 9090, Map.of()));
    try (GrpcChannelPool pool =
        new GrpcChannelPool(
            "night-im-message",
            selector,
            "10.0.0.1",
            9090,
            (host, port) -> {
              created.add(host + ":" + port);
              return mockChannel();
            })) {
      pool.channel();
      pool.channel();
      pool.channel();
    }
    assertEquals(List.of("10.0.0.2:9090", "10.0.0.3:9090"), created);
  }

  @Test
  void fallsBackWhenSelectorThrows() {
    AtomicReference<String> created = new AtomicReference<>();
    ServiceInstanceSelector selector =
        name -> {
          throw new IllegalStateException("nacos down");
        };
    try (GrpcChannelPool pool =
        new GrpcChannelPool(
            "night-im-message",
            selector,
            "10.0.0.1",
            9090,
            (host, port) -> {
              created.set(host + ":" + port);
              return mockChannel();
            })) {
      assertNotNull(pool.channel());
    }
    assertEquals("10.0.0.1:9090", created.get());
  }

  @Test
  void usesGrpcPortMetadataInsteadOfInstancePort() {
    AtomicReference<String> created = new AtomicReference<>();
    ServiceInstanceSelector selector =
        name -> List.of(new ServiceInstance("a", "10.0.0.2", 8084, Map.of("grpc-port", "9090")));
    try (GrpcChannelPool pool =
        GrpcChannelPool.forGrpc(
            "night-im-message",
            selector,
            "10.0.0.1",
            9090,
            (host, port) -> {
              created.set(host + ":" + port);
              return mockChannel();
            })) {
      assertNotNull(pool.channel());
    }
    assertEquals("10.0.0.2:9090", created.get());
  }

  private static ManagedChannel mockChannel() {
    ManagedChannel channel = mock(ManagedChannel.class);
    try {
      when(channel.awaitTermination(anyLong(), any(TimeUnit.class))).thenReturn(true);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
    return channel;
  }
}
