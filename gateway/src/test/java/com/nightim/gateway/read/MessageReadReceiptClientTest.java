package com.nightim.gateway.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.read.dto.ReadReceiptView;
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

/** 用本地 HttpServer 验证 Gateway -> Message 的已读名单路径与身份请求头， 不依赖 Message 进程，也不占用固定端口。 */
class MessageReadReceiptClientTest {

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final AtomicReference<String> path = new AtomicReference<>();
  private final AtomicReference<String> actorHeader = new AtomicReference<>();
  private final AtomicBoolean errorMode = new AtomicBoolean();

  private HttpServer server;
  private MessageReadReceiptClient client;

  @BeforeEach
  void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", this::handle);
    server.start();
    client =
        new MessageReadReceiptClient(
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
  void sendsActorHeaderAndParsesReceipts() {
    ReadReceiptView view = client.listReadReceipts(9L, 3L, "m-1");

    assertThat(view).isEqualTo(new ReadReceiptView(2, List.of("12", "13")));
    assertThat(path.get()).isEqualTo("/internal/v1/tenants/9/messages/m-1/read-receipts");
    assertThat(actorHeader.get()).isEqualTo("3");
  }

  @Test
  void mapsMessageBusinessErrorCode() {
    errorMode.set(true);

    assertThatThrownBy(() -> client.listReadReceipts(9L, 3L, "m-1"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40402));
  }

  private void handle(HttpExchange exchange) throws IOException {
    path.set(exchange.getRequestURI().getPath());
    actorHeader.set(exchange.getRequestHeaders().getFirst("X-Actor-Member-Id"));

    int status = 200;
    String body;
    if (errorMode.get()) {
      status = 404;
      body = "{\"code\":40402,\"message\":\"消息不存在\",\"data\":null,\"requestId\":null}";
    } else {
      body =
          objectMapper.writeValueAsString(
              ApiResponse.ok(new ReadReceiptView(2, List.of("12", "13"))));
    }

    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
