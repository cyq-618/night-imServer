package com.nightim.dispatch.presence;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.presence.PresenceKey;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.dispatch.config.DispatchProperties;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.RedisPassword;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 真实 Redis 的在线设备扫描用例。默认不执行；设置 NIGHT_IM_REDIS_HOST 后手动跑。 */
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_REDIS_HOST", matches = ".+")
class RedisPresenceRouteLocatorIT {

  private static final long TTL_MS = 10_000;

  private LettuceConnectionFactory factory;
  private StringRedisTemplate redis;
  private RedisPresenceRouteLocator locator;
  private long tenantId;
  private long memberId;
  private long otherMemberId;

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
    locator = new RedisPresenceRouteLocator(redis, new DispatchProperties.Presence(200, 10));
    tenantId = 900_000L + (System.nanoTime() % 100_000L);
    memberId = 71L;
    otherMemberId = 72L;
  }

  @AfterEach
  void tearDown() {
    if (redis != null) {
      redis.delete(
          List.of(
              PresenceKey.of(tenantId, memberId, "dev-a"),
              PresenceKey.of(tenantId, memberId, "dev-b"),
              PresenceKey.of(tenantId, memberId, "dev-expired"),
              PresenceKey.of(tenantId, otherMemberId, "dev-c")));
    }
    if (factory != null) {
      factory.destroy();
    }
  }

  @Test
  void scansOnlyTargetMembersDevices() {
    writeRoute(memberId, "dev-a", "node-a", "conn-a", System.currentTimeMillis() + TTL_MS);
    writeRoute(memberId, "dev-b", "node-b", "conn-b", System.currentTimeMillis() + TTL_MS);
    writeRoute(otherMemberId, "dev-c", "node-c", "conn-c", System.currentTimeMillis() + TTL_MS);

    List<PresenceRoute> routes = locator.findRoutes(tenantId, memberId);

    assertThat(routes)
        .extracting(PresenceRoute::deviceId)
        .containsExactlyInAnyOrder("dev-a", "dev-b");
    assertThat(routes)
        .extracting(PresenceRoute::nodeId)
        .containsExactlyInAnyOrder("node-a", "node-b");
    assertThat(routes)
        .extracting(PresenceRoute::connectionId)
        .containsExactlyInAnyOrder("conn-a", "conn-b");
  }

  @Test
  void skipsRouteWhoseExpireAtAlreadyPassed() {
    writeRoute(memberId, "dev-expired", "node-a", "conn-old", System.currentTimeMillis() - 1_000L);

    assertThat(locator.findRoutes(tenantId, memberId)).isEmpty();
  }

  private void writeRoute(
      long member, String deviceId, String nodeId, String connectionId, long expireAt) {
    String key = PresenceKey.of(tenantId, member, deviceId);
    redis
        .opsForHash()
        .putAll(
            key,
            java.util.Map.of(
                PresenceKey.FIELD_NODE_ID, nodeId,
                PresenceKey.FIELD_CONNECTION_ID, connectionId,
                PresenceKey.FIELD_EXPIRE_AT, Long.toString(expireAt)));
    redis.expire(key, TTL_MS, TimeUnit.MILLISECONDS);
  }
}
