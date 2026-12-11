package com.nightim.common.metrics;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 面向 Prometheus 的最小 HTTP 端点，供没有 Web 容器的服务（Connect/Dispatch）使用。 只暴露 /metrics 与
 * /health，绑定独立端口，不占用业务端口。
 */
public final class MetricsHttpServer implements AutoCloseable {

  private static final String METRICS_CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";

  private final HttpServer server;
  private final ExecutorService executor;

  /** 在指定端口创建指标与健康端点。 */
  public MetricsHttpServer(PrometheusMeterRegistry registry, int port) throws IOException {
    this.server = HttpServer.create(new InetSocketAddress(port), 0);
    this.executor =
        Executors.newSingleThreadExecutor(
            runnable -> {
              Thread thread = new Thread(runnable, "metrics-http");
              thread.setDaemon(true);
              return thread;
            });
    server.setExecutor(executor);
    server.createContext(
        "/metrics", exchange -> respond(exchange, registry.scrape(), METRICS_CONTENT_TYPE));
    server.createContext(
        "/health", exchange -> respond(exchange, "UP", "text/plain; charset=utf-8"));
  }

  /** 启动指标 HTTP 服务，开始监听 /metrics 与 /health。 */
  public void start() {
    server.start();
  }

  /** 获取实际监听端口。 */
  public int port() {
    return server.getAddress().getPort();
  }

  /** 停止监听并关闭指标线程池。 */
  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }

  /** 仅响应 GET，其他方法返回 405；成功时按指定内容类型返回 200。 */
  private static void respond(HttpExchange exchange, String body, String contentType)
      throws IOException {
    try (exchange) {
      if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
        exchange.sendResponseHeaders(405, -1);
        return;
      }
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().set("Content-Type", contentType);
      exchange.sendResponseHeaders(200, bytes.length);
      try (OutputStream output = exchange.getResponseBody()) {
        output.write(bytes);
      }
    }
  }
}
