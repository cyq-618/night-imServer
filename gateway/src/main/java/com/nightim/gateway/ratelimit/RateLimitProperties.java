package com.nightim.gateway.ratelimit;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Gateway 第一道限流配置。默认用 Redis 做多实例共享计数，失败回退本机； 只用于挡登录爆破和高频刷接口，不作精确配额。 */
@ConfigurationProperties(prefix = "nightim.gateway.rate-limit")
public record RateLimitProperties(
    /** 是否启用限流。 */
    Boolean enabled,
    /** 登录类接口每 IP 每分钟额度。 */
    Integer loginPerMinutePerIp,
    /** 通用接口每 IP 每秒额度。 */
    Integer apiPerSecondPerIp,
    /** 本机限流最大 key 数。 */
    Integer maxKeys,
    /** 是否启用 Redis 全局限流。 */
    Boolean distributedEnabled,
    /** 可信代理地址列表。 */
    List<String> trustedProxies) {

  /** 归一化缺省值，非法额度回落到默认。 */
  public RateLimitProperties {
    if (enabled == null) {
      enabled = Boolean.TRUE;
    }
    if (loginPerMinutePerIp == null || loginPerMinutePerIp <= 0) {
      loginPerMinutePerIp = 10;
    }
    if (apiPerSecondPerIp == null || apiPerSecondPerIp <= 0) {
      apiPerSecondPerIp = 100;
    }
    if (maxKeys == null || maxKeys <= 0) {
      maxKeys = 10_000;
    }
    if (distributedEnabled == null) {
      distributedEnabled = Boolean.FALSE;
    }
    if (trustedProxies == null) {
      trustedProxies = List.of();
    }
  }

  /** 判断是否启用限流。 */
  public boolean enabledOrDefault() {
    return Boolean.TRUE.equals(enabled);
  }

  /** 判断是否启用 Redis 全局限流。 */
  public boolean distributedEnabledOrDefault() {
    return Boolean.TRUE.equals(distributedEnabled);
  }
}
