package com.nightim.common.nacos;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Nacos 服务注册/发现配置。只用于注册与发现，不做配置中心：密钥与连接串仍走环境变量。 enabled 默认 false，未显式开启时所有客户端继续使用配置文件地址。 */
@ConfigurationProperties(prefix = "nightim.nacos")
public record NacosProperties(
    /** 是否启用 Nacos。 */
    boolean enabled,
    /** Nacos 服务地址。 */
    String serverAddr,
    /** 命名空间。 */
    String namespace,
    /** 分组名。 */
    String group,
    /** 鉴权用户名。 */
    String username,
    /** 鉴权密码。 */
    String password,
    /** 集群名。 */
    String cluster,
    /** 注册实例 IP。 */
    String instanceIp,
    /** 注册服务名。 */
    String serviceName,
    /** 注册实例端口。 */
    int port,
    /** 注册元数据。 */
    Map<String, String> metadata,
    /** 是否启用注册。 */
    Boolean registerEnabled,
    /** 是否启用发现。 */
    Boolean discoveryEnabled) {

  /** 填充配置默认值。 */
  public NacosProperties {
    if (serverAddr == null || serverAddr.isBlank()) {
      serverAddr = "127.0.0.1:8848";
    }
    if (namespace == null) {
      namespace = "";
    }
    if (group == null || group.isBlank()) {
      group = "DEFAULT_GROUP";
    }
    if (cluster == null || cluster.isBlank()) {
      cluster = "DEFAULT";
    }
    if (serviceName == null) {
      serviceName = "";
    }
    if (metadata == null) {
      metadata = Map.of();
    }
    // 未显式配置时默认开启：enabled 是总开关，register/discovery 只用于单侧降级。
    if (registerEnabled == null) {
      registerEnabled = Boolean.TRUE;
    }
    if (discoveryEnabled == null) {
      discoveryEnabled = Boolean.TRUE;
    }
  }

  /** 没有服务名或端口时无法注册，直接跳过而不是注册一个不可路由的实例。 */
  public boolean registrationReady() {
    return Boolean.TRUE.equals(registerEnabled) && !serviceName.isBlank() && port > 0;
  }

  /** 判断是否配置了鉴权用户名。 */
  public boolean hasCredentials() {
    return username != null && !username.isBlank();
  }
}
