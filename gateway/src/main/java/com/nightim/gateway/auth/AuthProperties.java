package com.nightim.gateway.auth;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nightim.auth")
public record AuthProperties(
    /** 核心服务基础地址。 */
    String coreBaseUrl,
    /** JWT 相关配置。 */
    Jwt jwt) {

  /** JWT 密钥路径与有效期配置。 */
  public record Jwt(
      /** 私钥路径。 */
      String privateKeyPath,
      /** 公钥路径。 */
      String publicKeyPath,
      /** 签发方。 */
      String issuer,
      /** 接收方。 */
      String audience,
      /** 访问令牌有效期。 */
      Duration accessTtl,
      /** 刷新令牌有效期。 */
      Duration refreshTtl,
      /** 租户选择凭证有效期。 */
      Duration selectionTtl) {}
}
