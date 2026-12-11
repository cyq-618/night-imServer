package com.nightim.gateway.sync;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Message 服务内部 HTTP 地址。Gateway 只作为业务入口转发同步请求，不直接读写消息表。 */
@ConfigurationProperties(prefix = "nightim.message")
public record MessageClientProperties(
    /** Message 服务基础地址。 */
    String baseUrl) {

  /** 未配置时回落到本地默认地址。 */
  public MessageClientProperties {
    if (baseUrl == null || baseUrl.isBlank()) {
      baseUrl = "http://127.0.0.1:8084";
    }
  }
}
