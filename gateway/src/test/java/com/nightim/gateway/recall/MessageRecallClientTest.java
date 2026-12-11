package com.nightim.gateway.recall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.recall.dto.RecallResultView;
import com.nightim.gateway.sync.MessageClientProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 验证 Gateway -> Message 的撤回路径、身份请求头与业务错误码透传。 */
class MessageRecallClientTest {

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final AtomicReference<String> method = new AtomicReference<>();
  private final AtomicReference<String> path = new AtomicReference<>();
  private final AtomicReference<String> actorHeader = new AtomicReference<>();
  private final AtomicBoolean errorMode = new AtomicBoolean();

  private HttpServer server;
  private MessageRecallClient client;

  @BeforeEach
  void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", this::handle);
    server.start();
    client =
        new MessageRecallClient(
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
  void postsRecallWithActorHeaderAndParsesResult() {
    RecallResultView result = client.recall(9L, 3L, "m-1");

    assertThat(result).isEqualTo(new RecallResultView("m-1", 200L, 1000L));
    assertThat(method.get()).isEqualTo("POST");
    assertThat(path.get()).isEqualTo("/internal/v1/tenants/9/messages/m-1/recall");
    assertThat(actorHeader.get()).isEqualTo("3");
  }

  @Test
  void mapsRecallBusinessErrorCode() {
    errorMode.set(true);

    assertThatThrownBy(() -> client.recall(9L, 3L, "m-1"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40307));
  }

  private void handle(HttpExchange exchange) throws IOException {
    method.set(exchange.getRequestMethod());
    path.set(exchange.getRequestURI().getPath());
    actorHeader.set(exchange.getRequestHeaders().getFirst("X-Actor-Member-Id"));

    int status = 200;
    String response;
    if (errorMode.get()) {
      status = 403;
      response = "{\"code\":40307,\"message\":\"无权撤回该消息\",\"data\":null,\"requestId\":null}";
    } else {
      response =
          objectMapper.writeValueAsString(ApiResponse.ok(new RecallResultView("m-1", 200L, 1000L)));
    }
    byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
