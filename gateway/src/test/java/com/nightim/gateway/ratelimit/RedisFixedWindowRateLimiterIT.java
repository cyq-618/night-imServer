package com.nightim.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 真实 Redis 的全局限流计数用例。默认不执行；设置 NIGHT_IM_REDIS_HOST 后手动跑： NIGHT_IM_REDIS_HOST=... .\mvnw.cmd -pl
 * gateway -am test "-Dtest=RedisFixedWindowRateLimiterIT" "-Dsurefire.failIfNoSpecifiedTests=false"
 */
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_REDIS_HOST", matches = ".+")
class RedisFixedWindowRateLimiterIT {

  private LettuceConnectionFactory factory;
  private StringRedisTemplate redis;

  @BeforeEach
  void setUp() {
    RedisStandaloneConfiguration configuration =
        new RedisStandaloneConfiguration(
            System.getenv("NIGHT_IM_REDIS_HOST"),
            Integer.parseInt(System.getenv().getOrDefault("NIGHT_IM_REDIS_PORT", "6379")));
    String password = System.getenv("NIGHT_IM_REDIS_PASSWORD");
    if (password != null && !password.isBlank()) {
      configuration.setPassword(RedisPassword.of(password));
    }
    factory = new LettuceConnectionFactory(configuration);
    factory.afterPropertiesSet();
    redis = new StringRedisTemplate(factory);
    redis.afterPropertiesSet();
  }

  @AfterEach
  void tearDown() {
    if (factory != null) {
      factory.destroy();
    }
  }

  @Test
  void sharesCountAcrossInstancesAndSetsTtl() {
    String key = "nightim:test:ratelimit:" + UUID.randomUUID();
    RedisFixedWindowRateLimiter first = new RedisFixedWindowRateLimiter(redis, 60_000L, 2);
    RedisFixedWindowRateLimiter second = new RedisFixedWindowRateLimiter(redis, 60_000L, 2);

    assertThat(first.tryAcquire(key).allowed()).isTrue();
    assertThat(second.tryAcquire(key).allowed()).isTrue();
    FixedWindowRateLimiter.Decision denied = first.tryAcquire(key);
    assertThat(denied.allowed()).isFalse();
    assertThat(denied.retryAfterSeconds()).isBetween(1L, 60L);

    Long ttlMillis = redis.getExpire(key, TimeUnit.MILLISECONDS);
    assertThat(ttlMillis).isPositive();
    redis.delete(key);
  }
}
