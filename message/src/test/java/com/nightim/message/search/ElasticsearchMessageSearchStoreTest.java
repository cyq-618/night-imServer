package com.nightim.message.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.message.search.config.MessageSearchProperties;
import com.nightim.message.search.dto.BulkIndexResult;
import com.nightim.message.search.dto.MessageSearchDocument;
import com.nightim.message.search.dto.MessageSearchPage;
import com.nightim.message.search.dto.MessageSearchQuery;
import com.nightim.message.search.store.ElasticsearchMessageSearchStore;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 用本地假 HTTP 服务验证 ES 请求路径、过滤条件、NDJSON 批量格式与响应解析， 不依赖真实 Elasticsearch。 */
class ElasticsearchMessageSearchStoreTest {

  private static final String SEARCH_RESPONSE =
      """
            {
              "hits": {
                "hits": [
                  {
                    "_source": {
                      "message_uuid": "m-1",
                      "tenant_id": 1,
                      "conversation_id": 200,
                      "conversation_type": "GROUP",
                      "seq": 5,
                      "sender_member_id": 10,
                      "msg_type": "TEXT",
                      "text": "hello world",
                      "created_at": 1000,
                      "recalled": false
                    },
                    "highlight": {
                      "text": ["[[H]]hello[[/H]] world"]
                    },
                    "sort": [1000, 5, "m-1"]
                  }
                ]
              }
            }
            """;

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final AtomicReference<String> indexBody = new AtomicReference<>();
  private final AtomicReference<String> searchBody = new AtomicReference<>();
  private final AtomicReference<String> bulkBody = new AtomicReference<>();
  private final AtomicReference<String> updateBody = new AtomicReference<>();

  private HttpServer server;
  private RestClient client;
  private ElasticsearchMessageSearchStore store;

  @BeforeEach
  void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", this::handle);
    server.start();
    client =
        RestClient.builder(new HttpHost("127.0.0.1", server.getAddress().getPort(), "http"))
            .build();
    store =
        new ElasticsearchMessageSearchStore(
            client,
            new MessageSearchProperties(
                true,
                List.of("http://127.0.0.1:" + server.getAddress().getPort()),
                "nightim_test",
                "standard",
                20,
                50,
                200,
                1000,
                5000),
            objectMapper);
  }

  @AfterEach
  void tearDown() throws IOException {
    if (client != null) {
      client.close();
    }
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void indexesDocumentWithSnakeCaseFields() {
    store.index(document());

    assertThat(indexBody.get())
        .contains("\"message_uuid\":\"m-1\"")
        .contains("\"file_name\":\"report.pdf\"")
        .contains("\"recalled\":false");
  }

  @Test
  void searchesWithTenantConversationAndAttachmentFilters() {
    MessageSearchQuery query =
        new MessageSearchQuery(
            1L, List.of(200L, 201L), "hello", null, null, true, null, null, 1, null);

    MessageSearchPage page = store.search(query);

    assertThat(page.items()).hasSize(1);
    assertThat(page.items().get(0).messageId()).isEqualTo("m-1");
    assertThat(page.items().get(0).snippet()).isEqualTo("[[H]]hello[[/H]] world");
    assertThat(page.nextCursor()).isNotBlank();

    String body = searchBody.get();
    assertThat(body)
        .contains("\"tenant_id\":1")
        .contains("\"conversation_id\":[200,201]")
        .contains("\"recalled\":false")
        .contains("\"field\":\"file_name\"")
        .contains("\"multi_match\"")
        .contains("\"text^2\"")
        .contains("\"file_name.parts^1.5\"");
  }

  @Test
  void encodesSortValuesIntoNextCursor() throws Exception {
    MessageSearchPage page =
        store.search(
            new MessageSearchQuery(
                1L, List.of(200L), "hello", null, null, null, null, null, 1, null));

    JsonNode sort = objectMapper.readTree(Base64.getUrlDecoder().decode(page.nextCursor()));
    assertThat(sort.get(0).asLong()).isEqualTo(1000L);
    assertThat(sort.get(1).asLong()).isEqualTo(5L);
    assertThat(sort.get(2).asText()).isEqualTo("m-1");
  }

  @Test
  void bulkIndexWritesNdjson() {
    BulkIndexResult result = store.bulkIndex(List.of(document(), document()));

    assertThat(result.indexedCount()).isEqualTo(2);
    assertThat(result.failedCount()).isZero();
    assertThat(bulkBody.get())
        .contains("{\"index\":{\"_index\":\"nightim_test\",\"_id\":\"m-1\"}}")
        .contains("\n");
  }

  @Test
  void markRecalledClearsSearchableFields() {
    store.markRecalled(1L, "m-1", 1000L);

    assertThat(updateBody.get())
        .contains("\"recalled\":true")
        .contains("\"text\":null")
        .contains("\"file_name\":null");
  }

  private void handle(HttpExchange exchange) throws IOException {
    String method = exchange.getRequestMethod();
    String path = exchange.getRequestURI().getPath();
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    if ("PUT".equals(method) && "/nightim_test".equals(path)) {
      send(exchange, 200, "{\"acknowledged\":true}");
      return;
    }
    if ("PUT".equals(method) && path.startsWith("/nightim_test/_doc/")) {
      indexBody.set(body);
      send(exchange, 201, "{\"result\":\"created\"}");
      return;
    }
    if ("POST".equals(method) && path.startsWith("/nightim_test/_update/")) {
      updateBody.set(body);
      send(exchange, 200, "{\"result\":\"updated\"}");
      return;
    }
    if ("POST".equals(method) && "/nightim_test/_search".equals(path)) {
      searchBody.set(body);
      send(exchange, 200, SEARCH_RESPONSE);
      return;
    }
    if ("POST".equals(method) && "/_bulk".equals(path)) {
      bulkBody.set(body);
      send(exchange, 200, "{\"errors\":false,\"items\":[]}");
      return;
    }
    send(exchange, 404, "{}");
  }

  private static void send(HttpExchange exchange, int status, String response) throws IOException {
    byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }

  private static MessageSearchDocument document() {
    return new MessageSearchDocument(
        "m-1",
        1L,
        200L,
        "GROUP",
        5L,
        10L,
        "FILE",
        null,
        "report.pdf",
        1024L,
        "application/pdf",
        1000L,
        false,
        null);
  }
}
