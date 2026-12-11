package com.nightim.gateway.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.gateway.attachment.dto.DownloadUrlView;
import com.nightim.gateway.attachment.dto.UploadCredentialRequest;
import com.nightim.gateway.attachment.dto.UploadCredentialView;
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

/** 用本地 HttpServer 验证 Gateway -> Message 的附件路径、方法、身份请求头与请求体， 不依赖 Message 进程，也不连接对象存储。 */
class AttachmentClientTest {

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final AtomicReference<String> method = new AtomicReference<>();
  private final AtomicReference<String> path = new AtomicReference<>();
  private final AtomicReference<String> actorHeader = new AtomicReference<>();
  private final AtomicReference<String> body = new AtomicReference<>();
  private final AtomicBoolean errorMode = new AtomicBoolean();

  private HttpServer server;
  private AttachmentClient client;

  @BeforeEach
  void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", this::handle);
    server.start();
    client =
        new AttachmentClient(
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
  void postsUploadCredentialWithTokenIdentity() {
    UploadCredentialView view =
        client.createUploadCredential(
            9L, 3L, new UploadCredentialRequest("photo.png", 1024L, "image/png", "sha256-abc"));

    assertThat(view.fileId()).isEqualTo("file-1");
    assertThat(view.uploadUrl()).isEqualTo("https://storage/upload");
    assertThat(method.get()).isEqualTo("POST");
    assertThat(path.get()).isEqualTo("/internal/v1/tenants/9/attachments/upload-credentials");
    assertThat(actorHeader.get()).isEqualTo("3");
    assertThat(body.get())
        .contains("\"fileName\":\"photo.png\"")
        .contains("\"fileSize\":1024")
        .contains("\"contentType\":\"image/png\"");
  }

  @Test
  void getsDownloadUrlWithTokenIdentity() {
    DownloadUrlView view = client.downloadUrl(9L, 3L, "file-1");

    assertThat(view.downloadUrl()).isEqualTo("https://storage/download");
    assertThat(view.fileName()).isEqualTo("photo.png");
    assertThat(method.get()).isEqualTo("GET");
    assertThat(path.get()).isEqualTo("/internal/v1/tenants/9/attachments/file-1/download-url");
    assertThat(actorHeader.get()).isEqualTo("3");
  }

  @Test
  void mapsMessageBusinessErrorCode() {
    errorMode.set(true);

    assertThatThrownBy(() -> client.downloadUrl(9L, 3L, "file-1"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40905));
  }

  private void handle(HttpExchange exchange) throws IOException {
    method.set(exchange.getRequestMethod());
    path.set(exchange.getRequestURI().getPath());
    actorHeader.set(exchange.getRequestHeaders().getFirst("X-Actor-Member-Id"));
    body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));

    int status = 200;
    String response;
    if (errorMode.get()) {
      status = 409;
      response = "{\"code\":40905,\"message\":\"附件已被消息使用\",\"data\":null,\"requestId\":null}";
    } else if ("POST".equals(method.get())) {
      response =
          objectMapper.writeValueAsString(
              ApiResponse.ok(
                  new UploadCredentialView(
                      "file-1", "https://storage/upload", "image/png", 1000L)));
    } else {
      response =
          objectMapper.writeValueAsString(
              ApiResponse.ok(
                  new DownloadUrlView(
                      "file-1",
                      "photo.png",
                      1024L,
                      "image/png",
                      "https://storage/download",
                      1000L)));
    }

    byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }
}
