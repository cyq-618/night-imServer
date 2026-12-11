package com.nightim.gateway.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.search.dto.MessageSearchItem;
import com.nightim.gateway.search.dto.MessageSearchRequest;
import com.nightim.gateway.search.dto.MessageSearchResponse;
import com.nightim.gateway.sync.MessageClientProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MessageSearchClientTest {

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final AtomicReference<String> method = new AtomicReference<>();
  private final AtomicReference<String> path = new AtomicReference<>();
  private final AtomicReference<String> actorHeader = new AtomicReference<>();
  private final AtomicReference<String> body = new AtomicReference<>();
  private final AtomicBoolean errorMode = new AtomicBoolean();

  private HttpServer server;
  private MessageSearchClient client;

  @BeforeEach
  void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", this::handle);
    server.start();
    client =
        new MessageSearchClient(
            new MessageClientProperties("http://127.0.0.1:" + server.getAddress().getPort()),
            objectMapper,
            ServiceInstanceSelector.empty());
  }

  @AfterEach
  void tearDown() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void postsSearchWithActorHeaderAndParsesPage() {
    MessageSearchRequest request =
        new MessageSearchRequest("hello", 200L, null, null, true, null, null, 20, null);

    MessageSearchResponse response = client.search(9L, 3L, request);

    assertThat(response.items()).hasSize(1);
    assertThat(response.items().get(0).messageId()).isEqualTo("m-1");
    assertThat(response.nextCursor()).isEqualTo("cursor-1");
    assertThat(method.get()).isEqualTo("POST");
    assertThat(path.get()).isEqualTo("/internal/v1/tenants/9/search/messages");
    assertThat(actorHeader.get()).isEqualTo("3");
    assertThat(body.get()).contains("\"keyword\":\"hello\"").contains("\"hasAttachment\":true");
  }

  @Test
  void mapsSearchUnavailableError() {
    errorMode.set(true);

    assertThatThrownBy(
            () ->
                client.search(
                    9L,
                    3L,
                    new MessageSearchRequest(
                        "hello", null, null, null, null, null, null, null, null)))
        .isInstanceOf(BusinessException.class)
        .satisfies(
            error -> assertThat(((BusinessException) error).errorCode().code()).isEqualTo(50301));
  }

  private void handle(HttpExchange exchange) throws IOException {
    method.set(exchange.getRequestMethod());
    path.set(exchange.getRequestURI().getPath());
    actorHeader.set(exchange.getRequestHeaders().getFirst("X-Actor-Member-Id"));
    body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));

    int status = 200;
    String response;
    if (errorMode.get()) {
      status = 503;
      response = "{\"code\":50301,\"message\":\"搜索服务不可用\",\"data\":null,\"requestId\":null}";
    } else {
      MessageSearchItem item =
          new MessageSearchItem(
              "m-1", 200L, "GROUP", 5L, 10L, "TEXT", "hello", null, null, null, 1000L);
      response =
          objectMapper.writeValueAsString(
              ApiResponse.ok(new MessageSearchResponse(List.of(item), "cursor-1")));
    }
    byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
