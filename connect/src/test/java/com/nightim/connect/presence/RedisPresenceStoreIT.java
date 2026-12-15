package com.nightim.connect.presence;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.device.DeviceRegistryKey;
import com.nightim.common.presence.PresenceCodecV2;
import com.nightim.common.presence.PresenceKey;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.presence.PresenceValueV2;
import com.nightim.connect.metrics.PresenceMetrics;
import java.util.List;
import java.util.Map;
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
      redis.delete(
          List.of(
              PresenceKey.of(tenantId, memberId, deviceId),
              PresenceKey.of(tenantId, memberId, "dev-a"),
              PresenceKey.of(tenantId, memberId, "dev-b"),
              PresenceKey.of(tenantId, memberId, "dev-c"),
              PresenceKey.of(tenantId, memberId, "dev-mid"),
              PresenceKey.of(tenantId, memberId, "dev-new"),
              PresenceKey.of(tenantId, memberId, "dev-old"),
              PresenceKey.of(tenantId, memberId, "dev-owner-DUAL_V1"),
              PresenceKey.of(tenantId, memberId, "dev-owner-DUAL_V2"),
              PresenceKey.memberKeyV2(tenantId, memberId)));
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

  @Test
  void v2RegisterWritesMemberHashJsonAndTtl() throws Exception {
    RedisPresenceStore v2 = store(PresenceWriteMode.V2, 64);
    v2.register(tenantId, memberId, deviceId, "conn-a");
    assertThat(v2.awaitIdle(2_000)).isTrue();

    String key = PresenceKey.memberKeyV2(tenantId, memberId);
    Map<Object, Object> fields = redis.opsForHash().entries(key);
    assertThat(fields).containsOnlyKeys(deviceId);
    PresenceValueV2 value = PresenceCodecV2.decode(fields.get(deviceId).toString()).orElseThrow();
    assertThat(value.nodeId()).isEqualTo(NODE_ID);
    assertThat(value.connectionId()).isEqualTo("conn-a");
    assertThat(value.expireAt()).isGreaterThan(System.currentTimeMillis());
    Long ttl = redis.getExpire(key, TimeUnit.MILLISECONDS);
    assertThat(ttl).isNotNull().isPositive().isLessThanOrEqualTo(TTL_MS);

    PresenceRoute route = v2.find(tenantId, memberId, deviceId).orElseThrow();
    assertThat(route.deviceId()).isEqualTo(deviceId);
    assertThat(route.connectionId()).isEqualTo("conn-a");
  }

  @Test
  void v2FindFiltersExpiredField() {
    RedisPresenceStore v2 = store(PresenceWriteMode.V2, 64);
    String key = PresenceKey.memberKeyV2(tenantId, memberId);
    long expiredAt = System.currentTimeMillis() - 1L;
    redis
        .opsForHash()
        .put(
            key,
            deviceId,
            PresenceCodecV2.encode(new PresenceValueV2(NODE_ID, "conn-a", expiredAt)));

    assertThat(v2.find(tenantId, memberId, deviceId)).isEmpty();
  }

  @Test
  void v2RenewChecksOwnerExpiryAndMonotonicity() throws Exception {
    RedisPresenceStore v2 = store(PresenceWriteMode.V2, 64);
    v2.register(tenantId, memberId, deviceId, "conn-old");
    assertThat(v2.awaitIdle(2_000)).isTrue();
    v2.register(tenantId, memberId, deviceId, "conn-new");
    assertThat(v2.awaitIdle(2_000)).isTrue();
    assertThat(v2.find(tenantId, memberId, deviceId).orElseThrow().connectionId())
        .isEqualTo("conn-new");

    v2.renew(tenantId, memberId, deviceId, "conn-old");
    assertThat(v2.awaitIdle(2_000)).isTrue();
    assertThat(v2.find(tenantId, memberId, deviceId).orElseThrow().connectionId())
        .isEqualTo("conn-new");

    v2.remove(tenantId, memberId, deviceId, "conn-old");
    assertThat(v2.awaitIdle(2_000)).isTrue();
    assertThat(v2.find(tenantId, memberId, deviceId)).isPresent();

    Thread.sleep(5L);
    v2.renew(tenantId, memberId, deviceId, "conn-new");
    assertThat(v2.awaitIdle(2_000)).isTrue();
    v2.remove(tenantId, memberId, deviceId, "conn-new");
    assertThat(v2.awaitIdle(2_000)).isTrue();
    assertThat(v2.find(tenantId, memberId, deviceId)).isEmpty();
    assertThat(redis.hasKey(PresenceKey.memberKeyV2(tenantId, memberId))).isFalse();
  }

  @Test
  void v2RenewRejectsExpiredFieldWithoutRefreshing() throws Exception {
    RedisPresenceStore v2 = store(PresenceWriteMode.V2, 64);
    String key = PresenceKey.memberKeyV2(tenantId, memberId);
    long expiredAt = System.currentTimeMillis() - 1_000L;
    String expiredValue = PresenceCodecV2.encode(new PresenceValueV2(NODE_ID, "conn-a", expiredAt));
    redis.opsForHash().put(key, deviceId, expiredValue);

    v2.renew(tenantId, memberId, deviceId, "conn-a");
    assertThat(v2.awaitIdle(2_000)).isTrue();

    assertThat(redis.opsForHash().get(key, deviceId)).isEqualTo(expiredValue);
  }

  @Test
  void v2FieldHardLimitRejectsNewDeviceButAllowsReplace() throws Exception {
    RedisPresenceStore v2 = store(PresenceWriteMode.V2, 2);
    v2.register(tenantId, memberId, "dev-a", "conn-a");
    v2.register(tenantId, memberId, "dev-b", "conn-b");
    v2.register(tenantId, memberId, "dev-c", "conn-c");
    assertThat(v2.awaitIdle(2_000)).isTrue();

    String key = PresenceKey.memberKeyV2(tenantId, memberId);
    assertThat(redis.opsForHash().entries(key)).containsOnlyKeys("dev-a", "dev-b");

    v2.register(tenantId, memberId, "dev-a", "conn-a2");
    assertThat(v2.awaitIdle(2_000)).isTrue();
    PresenceValueV2 replaced =
        PresenceCodecV2.decode(redis.opsForHash().get(key, "dev-a").toString()).orElseThrow();
    assertThat(replaced.connectionId()).isEqualTo("conn-a2");
  }

  @Test
  void dualV1KeepsV1AuthorityAndBackfillsV2OnRenew() throws Exception {
    RedisPresenceStore dual = store(PresenceWriteMode.DUAL_V1, 64);
    String v1Key = PresenceKey.of(tenantId, memberId, deviceId);
    String v2Key = PresenceKey.memberKeyV2(tenantId, memberId);

    dual.register(tenantId, memberId, deviceId, "conn-a");
    assertThat(dual.awaitIdle(2_000)).isTrue();
    assertThat(redis.opsForHash().get(v1Key, PresenceKey.FIELD_CONNECTION_ID)).isEqualTo("conn-a");
    assertThat(redis.opsForHash().hasKey(v2Key, deviceId)).isTrue();

    redis.opsForHash().delete(v2Key, deviceId);
    Thread.sleep(5L);
    dual.renew(tenantId, memberId, deviceId, "conn-a");
    assertThat(dual.awaitIdle(2_000)).isTrue();
    PresenceValueV2 backfilled =
        PresenceCodecV2.decode(redis.opsForHash().get(v2Key, deviceId).toString()).orElseThrow();
    assertThat(backfilled.connectionId()).isEqualTo("conn-a");

    dual.remove(tenantId, memberId, deviceId, "conn-a");
    assertThat(dual.awaitIdle(2_000)).isTrue();
    assertThat(redis.hasKey(v1Key)).isFalse();
    assertThat(redis.hasKey(v2Key)).isFalse();
  }

  @Test
  void dualV2RebuildsMissingV1OnRenewAndRemovesBoth() throws Exception {
    RedisPresenceStore dual = store(PresenceWriteMode.DUAL_V2, 64);
    String v1Key = PresenceKey.of(tenantId, memberId, deviceId);
    String v2Key = PresenceKey.memberKeyV2(tenantId, memberId);

    dual.register(tenantId, memberId, deviceId, "conn-a");
    assertThat(dual.awaitIdle(2_000)).isTrue();
    assertThat(redis.hasKey(v1Key)).isTrue();
    assertThat(redis.opsForHash().hasKey(v2Key, deviceId)).isTrue();

    redis.delete(v1Key);
    Thread.sleep(5L);
    dual.renew(tenantId, memberId, deviceId, "conn-a");
    assertThat(dual.awaitIdle(2_000)).isTrue();
    assertThat(redis.opsForHash().get(v1Key, PresenceKey.FIELD_CONNECTION_ID)).isEqualTo("conn-a");

    dual.remove(tenantId, memberId, deviceId, "conn-a");
    assertThat(dual.awaitIdle(2_000)).isTrue();
    assertThat(redis.hasKey(v1Key)).isFalse();
    assertThat(redis.opsForHash().hasKey(v2Key, deviceId)).isFalse();
  }

  @Test
  void dualModesRejectStaleOwnerRenewAndRemove() throws Exception {
    for (PresenceWriteMode mode : List.of(PresenceWriteMode.DUAL_V1, PresenceWriteMode.DUAL_V2)) {
      RedisPresenceStore dual = store(mode, 64);
      String device = "dev-owner-" + mode.name();
      String v1Key = PresenceKey.of(tenantId, memberId, device);
      String v2Key = PresenceKey.memberKeyV2(tenantId, memberId);

      dual.register(tenantId, memberId, device, "conn-old");
      assertThat(dual.awaitIdle(2_000)).isTrue();
      dual.register(tenantId, memberId, device, "conn-new");
      assertThat(dual.awaitIdle(2_000)).isTrue();

      dual.renew(tenantId, memberId, device, "conn-old");
      assertThat(dual.awaitIdle(2_000)).isTrue();
      dual.remove(tenantId, memberId, device, "conn-old");
      assertThat(dual.awaitIdle(2_000)).isTrue();

      assertThat(redis.opsForHash().get(v1Key, PresenceKey.FIELD_CONNECTION_ID))
          .isEqualTo("conn-new");
      PresenceValueV2 current =
          PresenceCodecV2.decode(redis.opsForHash().get(v2Key, device).toString()).orElseThrow();
      assertThat(current.connectionId()).isEqualTo("conn-new");

      dual.remove(tenantId, memberId, device, "conn-new");
      assertThat(dual.awaitIdle(2_000)).isTrue();
      assertThat(redis.hasKey(v1Key)).isFalse();
      assertThat(redis.opsForHash().hasKey(v2Key, device)).isFalse();
    }
  }

  private RedisPresenceStore store(PresenceWriteMode mode, int hardLimit) {
    return new RedisPresenceStore(
        redis,
        NODE_ID,
        TTL_MS,
        DEVICE_TTL_MS,
        MAX_DEVICES,
        mode,
        hardLimit,
        presenceExecutor,
        PresenceMetrics.noop());
  }
}
