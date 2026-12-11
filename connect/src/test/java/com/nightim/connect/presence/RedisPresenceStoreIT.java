package com.nightim.connect.presence;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.device.DeviceRegistryKey;
import com.nightim.common.presence.PresenceKey;
import com.nightim.common.presence.PresenceRoute;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
 * 真实 Redis 的 Presence 语义用例。默认不执行；设置 NIGHT_IM_REDIS_HOST 后手动跑： NIGHT_IM_REDIS_HOST=...
 * NIGHT_IM_REDIS_PORT=... .\mvnw.cmd -pl connect -am test "-Dtest=RedisPresenceStoreIT"
 * "-Dsurefire.failIfNoSpecifiedTests=false"
 */
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_REDIS_HOST", matches = ".+")
class RedisPresenceStoreIT {

  private static final long TTL_MS = 5_000;
  private static final long DEVICE_TTL_MS = 60_000;
  private static final int MAX_DEVICES = 2;
  private static final String NODE_ID = "connect-it";

  private LettuceConnectionFactory factory;
  private StringRedisTemplate redis;
  private RedisPresenceStore store;
  private ExecutorService presenceExecutor;
  private long tenantId;
  private long memberId;
  private String deviceId;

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
    presenceExecutor = Executors.newSingleThreadExecutor();
    store =
        new RedisPresenceStore(
            redis, NODE_ID, TTL_MS, DEVICE_TTL_MS, MAX_DEVICES, presenceExecutor);
    tenantId = 900_000L + (System.nanoTime() % 100_000L);
    memberId = 42L;
    deviceId = "it-device";
  }

  @AfterEach
  void tearDown() throws Exception {
    if (redis != null) {
      redis.delete(PresenceKey.of(tenantId, memberId, deviceId));
      redis.delete(DeviceRegistryKey.of(tenantId, memberId));
    }
    if (presenceExecutor != null) {
      presenceExecutor.shutdownNow();
    }
    if (factory != null) {
      factory.destroy();
    }
  }

  @Test
  void registerWritesRouteAndTtl() throws Exception {
    store.register(tenantId, memberId, deviceId, "conn-a");
    assertThat(store.awaitIdle(2_000)).isTrue();

    PresenceRoute route = store.find(tenantId, memberId, deviceId).orElseThrow();
    assertThat(route.tenantId()).isEqualTo(tenantId);
    assertThat(route.memberId()).isEqualTo(memberId);
    assertThat(route.deviceId()).isEqualTo(deviceId);
    assertThat(route.nodeId()).isEqualTo(NODE_ID);
    assertThat(route.connectionId()).isEqualTo("conn-a");
    assertThat(route.expireAt()).isGreaterThan(System.currentTimeMillis());

    Long ttl = redis.getExpire(PresenceKey.of(tenantId, memberId, deviceId), TimeUnit.MILLISECONDS);
    assertThat(ttl).isNotNull().isPositive().isLessThanOrEqualTo(TTL_MS);
  }

  @Test
  void staleConnectionCannotRenewOrRemoveNewRoute() throws Exception {
    store.register(tenantId, memberId, deviceId, "conn-old");
    assertThat(store.awaitIdle(2_000)).isTrue();
    store.register(tenantId, memberId, deviceId, "conn-new");
    assertThat(store.awaitIdle(2_000)).isTrue();
    assertThat(store.find(tenantId, memberId, deviceId).orElseThrow().connectionId())
        .isEqualTo("conn-new");

    store.renew(tenantId, memberId, deviceId, "conn-old");
    assertThat(store.awaitIdle(2_000)).isTrue();
    assertThat(store.find(tenantId, memberId, deviceId).orElseThrow().connectionId())
        .isEqualTo("conn-new");

    store.remove(tenantId, memberId, deviceId, "conn-old");
    assertThat(store.awaitIdle(2_000)).isTrue();
    assertThat(store.find(tenantId, memberId, deviceId)).isPresent();

    store.remove(tenantId, memberId, deviceId, "conn-new");
    assertThat(store.awaitIdle(2_000)).isTrue();
    assertThat(store.find(tenantId, memberId, deviceId)).isEmpty();
  }

  @Test
  void findReturnsEmptyForUnknownDevice() {
    assertThat(store.find(tenantId, memberId, "missing-device")).isEmpty();
  }

  @Test
  void registerRecordsDeviceInRecentDeviceRegistry() throws Exception {
    store.register(tenantId, memberId, "dev-old", "conn-old");
    assertThat(store.awaitIdle(2_000)).isTrue();
    Thread.sleep(10L);
    store.register(tenantId, memberId, "dev-mid", "conn-mid");
    assertThat(store.awaitIdle(2_000)).isTrue();
    Thread.sleep(10L);
    store.register(tenantId, memberId, "dev-new", "conn-new");
    assertThat(store.awaitIdle(2_000)).isTrue();

    String key = DeviceRegistryKey.of(tenantId, memberId);
    // 上限 2 台：最旧的设备被裁掉，只保留最近认证的两台。
    assertThat(redis.opsForZSet().range(key, 0, -1)).containsExactly("dev-mid", "dev-new");
    Long ttl = redis.getExpire(key, TimeUnit.MILLISECONDS);
    assertThat(ttl).isNotNull().isPositive().isLessThanOrEqualTo(DEVICE_TTL_MS);
  }
}
