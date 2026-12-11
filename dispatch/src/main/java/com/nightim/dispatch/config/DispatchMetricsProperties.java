package com.nightim.dispatch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Dispatch 没有 Web 容器，Prometheus 指标走独立 HTTP 端口，和 gRPC 端口分开。 */
@ConfigurationProperties(prefix = "nightim.dispatch.metrics")
public record DispatchMetricsProperties(
    /** 指标 HTTP 监听端口。 */
    Integer port) {

  /** 填充指标端口默认值。 */
  public DispatchMetricsProperties {
    if (port == null || port <= 0) {
      port = 9102;
    }
  }
}
