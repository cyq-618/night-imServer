package com.nightim.gateway.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.sync.dto.ConversationSyncView;
import com.nightim.gateway.sync.dto.ConversationWatermarkView;
import com.nightim.gateway.sync.dto.OfflineCacheView;
import com.nightim.gateway.sync.dto.RecallItemView;
import com.nightim.gateway.sync.dto.RecallSyncView;
import com.nightim.gateway.sync.dto.SyncMessageView;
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

/** 用本地 HttpServer 验证 Gateway -> Message 的真实 HTTP 路径、查询参数与身份请求头， 不依赖 Message 进程，也不占用固定端口。 */
class MessageSyncClientTest {

  private static final SyncMessageView MESSAGE =
      new SyncMessageView(
          "m-1", "200", 1L, 3L, "cmid-1", "TEXT", "hi", null, null, 0L, null, null, 1000L, false,
          null);

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final AtomicReference<String> path = new AtomicReference<>();
  private final AtomicReference<String> query = new AtomicReference<>();
  private final AtomicReference<String> actorHeader = new AtomicReference<>();
  private final AtomicReference<String> deviceHeader = new AtomicReference<>();
  private final AtomicBoolean errorMode = new AtomicBoolean();

  private HttpServer server;
  private MessageSyncClient client;

  @BeforeEach
  void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", this::handle);
    server.start();
    client =
        new MessageSyncClient(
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
  void sendsActorHeaderAndParsesWatermarks() {
    List<ConversationWatermarkView> watermarks = client.listWatermarks(9L, 3L);

    assertThat(watermarks).containsExactly(new ConversationWatermarkView(200L, "GROUP", 7L));
    assertThat(path.get()).isEqualTo("/internal/v1/tenants/9/sync/conversations");
    assertThat(actorHeader.get()).isEqualTo("3");
    assertThat(deviceHeader.get()).isNull();
  }

  @Test
  void sendsCursorAndLimitAsQueryParameters() {
    ConversationSyncView view = client.syncConversation(9L, 3L, 200L, 5L, 10);

    assertThat(view.scannedThroughSeq()).isEqualTo(5L);
    assertThat(view.messages()).containsExactly(MESSAGE);
    assertThat(path.get()).isEqualTo("/internal/v1/tenants/9/sync/conversations/200/messages");
    assertThat(query.get()).isEqualTo("afterSeq=5&limit=10");
    assertThat(actorHeader.get()).isEqualTo("3");
    assertThat(deviceHeader.get()).isNull();
  }

  @Test
  void sendsDeviceHeaderOnlyForOfflineRead() {
    OfflineCacheView view = client.readOffline(9L, 3L, "device-7", 200L, 0L, null);

    assertThat(view.messages()).containsExactly(MESSAGE);
    assertThat(path.get()).isEqualTo("/internal/v1/tenants/9/sync/offline/conversations/200");
    assertThat(query.get()).isEqualTo("afterSeq=0");
    assertThat(actorHeader.get()).isEqualTo("3");
    assertThat(deviceHeader.get()).isEqualTo("device-7");
  }

  @Test
  void sendsRecallCursorAndLimitAsQueryParameters() {
    RecallSyncView view = client.listRecalls(9L, 3L, 200L, 500L, 20);

    assertThat(view)
        .isEqualTo(
            new RecallSyncView(200L, List.of(new RecallItemView("m-4", 4L, 1000L, 9L)), 999L));
    assertThat(path.get()).isEqualTo("/internal/v1/tenants/9/sync/conversations/200/recalls");
    assertThat(query.get()).isEqualTo("afterRecalledAt=500&limit=20");
    assertThat(actorHeader.get()).isEqualTo("3");
    assertThat(deviceHeader.get()).isNull();
  }

  @Test
  void mapsMessageBusinessErrorCode() {
    errorMode.set(true);

    assertThatThrownBy(() -> client.syncConversation(9L, 3L, 200L, 0L, 10))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40302));
  }

  private void handle(HttpExchange exchange) throws IOException {
    path.set(exchange.getRequestURI().getPath());
    query.set(exchange.getRequestURI().getQuery());
    actorHeader.set(exchange.getRequestHeaders().getFirst("X-Actor-Member-Id"));
    deviceHeader.set(exchange.getRequestHeaders().getFirst("X-Device-Id"));

    int status = 200;
    String body;
    if (errorMode.get()) {
      status = 403;
      body = "{\"code\":40302,\"message\":\"不在会话成员范围\",\"data\":null,\"requestId\":null}";
    } else if (path.get().endsWith("/messages")) {
      body =
          objectMapper.writeValueAsString(
              ApiResponse.ok(
                  new ConversationSyncView(200L, "SINGLE", 8L, 5L, true, List.of(MESSAGE))));
    } else if (path.get().endsWith("/recalls")) {
      body =
          objectMapper.writeValueAsString(
              ApiResponse.ok(
                  new RecallSyncView(
                      200L, List.of(new RecallItemView("m-4", 4L, 1000L, 9L)), 999L)));
    } else if (path.get().contains("/offline/")) {
      body =
          objectMapper.writeValueAsString(
              ApiResponse.ok(new OfflineCacheView(200L, 1L, false, List.of(MESSAGE))));
    } else {
      body =
          objectMapper.writeValueAsString(
              ApiResponse.ok(List.of(new ConversationWatermarkView(200L, "GROUP", 7L))));
    }

    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
