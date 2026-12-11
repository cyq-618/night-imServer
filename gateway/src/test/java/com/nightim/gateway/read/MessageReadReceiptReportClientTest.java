package com.nightim.gateway.read;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.read.dto.ReadReceiptReportRequest;
import com.nightim.gateway.read.dto.ReadReceiptReportResult;
import com.nightim.gateway.sync.MessageClientProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 验证 Gateway -> Message 的已读上报路径、身份请求头与请求体。 */
class MessageReadReceiptReportClientTest {

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final AtomicReference<String> method = new AtomicReference<>();
  private final AtomicReference<String> path = new AtomicReference<>();
  private final AtomicReference<String> actorHeader = new AtomicReference<>();
  private final AtomicReference<String> body = new AtomicReference<>();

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
  void postsItemsWithActorHeaderAndParsesResult() throws IOException {
    ReadReceiptReportResult result =
        client.reportReadReceipts(
            9L,
            3L,
            200L,
            new ReadReceiptReportRequest(
                List.of(
                    new ReadReceiptReportRequest.Item("m-1", 1L),
                    new ReadReceiptReportRequest.Item("m-2", 2L))));

    assertThat(result).isEqualTo(new ReadReceiptReportResult(2, 1));
    assertThat(method.get()).isEqualTo("POST");
    assertThat(path.get()).isEqualTo("/internal/v1/tenants/9/conversations/200/read-receipts");
    assertThat(actorHeader.get()).isEqualTo("3");
    JsonNode json = objectMapper.readTree(body.get());
    assertThat(json.get("items")).hasSize(2);
    assertThat(json.get("items").get(0).get("messageId").asText()).isEqualTo("m-1");
    assertThat(json.get("items").get(0).get("seq").asLong()).isEqualTo(1L);
  }

  private void handle(HttpExchange exchange) throws IOException {
    method.set(exchange.getRequestMethod());
    path.set(exchange.getRequestURI().getPath());
    actorHeader.set(exchange.getRequestHeaders().getFirst("X-Actor-Member-Id"));
    body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));

    String response =
        objectMapper.writeValueAsString(ApiResponse.ok(new ReadReceiptReportResult(2, 1)));
    byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
    exchange.sendResponseHeaders(200, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
