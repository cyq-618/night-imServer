package com.nightim.common.nacos;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.listener.EventListener;
import com.alibaba.nacos.api.naming.listener.NamingEvent;
import com.alibaba.nacos.api.naming.pojo.Instance;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NacosDiscoveryTest {

  private static final String SERVICE = "night-im-message";
  private static final String GROUP = "night-im";

  @Test
  void loadsInstancesOnceAndUpdatesOnSubscriptionEvent() throws Exception {
    NamingService naming = mock(NamingService.class);
    when(naming.selectInstances(eq(SERVICE), eq(GROUP), anyList(), eq(true)))
        .thenReturn(List.of(instance("10.0.0.8", 9090)));
    NacosDiscovery discovery = discovery(naming);

    List<ServiceInstance> first = discovery.instances(SERVICE);
    List<ServiceInstance> second = discovery.instances(SERVICE);

    assertEquals(1, first.size());
    assertEquals("10.0.0.8", first.get(0).host());
    assertEquals(9090, second.get(0).port());
    verify(naming, times(1)).selectInstances(SERVICE, GROUP, List.of("DEFAULT"), true);

    ArgumentCaptor<EventListener> listener = ArgumentCaptor.forClass(EventListener.class);
    verify(naming).subscribe(eq(SERVICE), eq(GROUP), eq(List.of("DEFAULT")), listener.capture());
    listener.getValue().onEvent(new NamingEvent(SERVICE, List.of(instance("10.0.0.9", 9191))));

    assertEquals("10.0.0.9", discovery.instances(SERVICE).get(0).host());
  }

  @Test
  void returnsEmptyWhenNacosUnavailable() {
    NacosConnection connection = mock(NacosConnection.class);
    when(connection.namingService()).thenReturn(null);
    NacosDiscovery discovery = new NacosDiscovery(connection, properties());

    assertTrue(discovery.instances(SERVICE).isEmpty());
  }

  @Test
  void returnsEmptyWhenDiscoveryDisabled() {
    NacosProperties disabled =
        new NacosProperties(
            true,
            "127.0.0.1:8848",
            "",
            GROUP,
            "",
            "",
            "DEFAULT",
            "",
            SERVICE,
            8084,
            Map.of(),
            true,
            false);
    NacosDiscovery discovery = new NacosDiscovery(mock(NacosConnection.class), disabled);

    assertTrue(discovery.instances(SERVICE).isEmpty());
  }

  private static NacosDiscovery discovery(NamingService naming) {
    NacosConnection connection = mock(NacosConnection.class);
    when(connection.namingService()).thenReturn(naming);
    return new NacosDiscovery(connection, properties());
  }

  private static NacosProperties properties() {
    return new NacosProperties(
        true,
        "127.0.0.1:8848",
        "",
        GROUP,
        "",
        "",
        "DEFAULT",
        "",
        SERVICE,
        8084,
        Map.of(),
        true,
        true);
  }

  private static Instance instance(String ip, int port) {
    Instance instance = new Instance();
    instance.setIp(ip);
    instance.setPort(port);
    instance.setHealthy(true);
    instance.setEnabled(true);
    instance.setMetadata(Map.of("grpc-port", "9090"));
    return instance;
  }
}
