package com.nightim.connect.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Connect 没有 Web 容器，Prometheus 指标走独立 HTTP 端口，避免占用 WebSocket/gRPC 端口。 */
@ConfigurationProperties(prefix = "nightim.connect.metrics")
public record ConnectMetricsProperties(
    /** 指标 HTTP 端口。 */
    Integer port) {

  /** 创建指标配置，端口非法时默认 9101。 */
  public ConnectMetricsProperties {
    if (port == null || port <= 0) {
      port = 9101;
    }
  }
}
