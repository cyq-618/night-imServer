package com.nightim.message.conversation.cache;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nightim.message.group-member-cache")
public record GroupMemberCacheProperties(
    /** 是否启用缓存。 */
    boolean enabled,
    /** 缓存 TTL（毫秒）。 */
    long ttlMs) {

  /** 创建缓存配置，TTL 非法时回退 60 秒。 */
  public GroupMemberCacheProperties {
    if (ttlMs <= 0) {
      ttlMs = 60_000L;
    }
  }
}
