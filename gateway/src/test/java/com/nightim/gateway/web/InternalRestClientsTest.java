package com.nightim.gateway.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.nightim.common.nacos.NacosServices;
import com.nightim.common.nacos.ServiceInstance;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class InternalRestClientsTest {

  @Test
  void rewritesRequestToDiscoveredInstance() throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/ping",
        exchange -> {
          byte[] body = "pong".getBytes();
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    try {
      // 回退地址故意不可达：能返回 pong 说明请求被改写到了发现的实例。
      ServiceInstanceSelector selector =
          name ->
              List.of(
                  new ServiceInstance("i-1", "127.0.0.1", server.getAddress().getPort(), Map.of()));
      RestClient client =
          InternalRestClients.create("http://127.0.0.1:1", selector, NacosServices.MESSAGE);

      String body = client.get().uri("/ping").retrieve().body(String.class);

      assertEquals("pong", body);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void keepsConfiguredBaseUrlWhenDiscoveryIsEmpty() throws IOException {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/ping",
        exchange -> {
          byte[] body = "fallback".getBytes();
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    try {
      RestClient client =
          InternalRestClients.create(
              "http://127.0.0.1:" + server.getAddress().getPort(),
              ServiceInstanceSelector.empty(),
              NacosServices.MESSAGE);

      String body = client.get().uri("/ping").retrieve().body(String.class);

      assertEquals("fallback", body);
    } finally {
      server.stop(0);
    }
  }
}
