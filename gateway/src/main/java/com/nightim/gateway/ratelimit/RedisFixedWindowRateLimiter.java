package com.nightim.gateway.ratelimit;

import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

/**
 * 多实例共享的固定窗口计数：INCR + PEXPIRE 在同一 Lua 中完成，避免并发下只加计数不设过期。 Redis 故障由调用方回退到本机 {@link
 * FixedWindowRateLimiter}。
 */
public final class RedisFixedWindowRateLimiter {

  private static final DefaultRedisScript<Long> INCREMENT_SCRIPT =
      new DefaultRedisScript<>(
          "local current = redis.call('INCR', KEYS[1]) "
              + "if current == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end "
              + "return current",
          Long.class);

  private final StringRedisTemplate redisTemplate;
  private final long windowMillis;
  private final int limit;

  /** 创建 Redis 固定窗口限流器。 */
  public RedisFixedWindowRateLimiter(
      StringRedisTemplate redisTemplate, long windowMillis, int limit) {
    this.redisTemplate = redisTemplate;
    this.windowMillis = windowMillis;
    this.limit = limit;
  }

  /** Lua 原子累加并首次设置过期，超限返回拒绝；Redis 异常由调用方回退本机限流。 */
  public FixedWindowRateLimiter.Decision tryAcquire(String key) {
    Long count = redisTemplate.execute(INCREMENT_SCRIPT, List.of(key), Long.toString(windowMillis));
    if (count == null || count <= limit) {
      return new FixedWindowRateLimiter.Decision(true, 0);
    }
    return new FixedWindowRateLimiter.Decision(false, Math.max(1, (windowMillis + 999) / 1000));
  }
}
