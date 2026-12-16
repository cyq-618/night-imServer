package com.nightim.dispatch.presence;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.device.DeviceRegistryKey;
import com.nightim.common.presence.PresenceCodecV2;
import com.nightim.common.presence.PresenceKey;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.presence.PresenceValueV2;
import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.config.PresenceReadMode;
import com.nightim.dispatch.device.RedisDeviceRegistryReader;
import com.nightim.dispatch.metrics.PresenceReadMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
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
 * 真实 Redis 的 Presence 读取用例（V1 旧扫描 / V2 成员 Hash 单查与 Pipeline 批量 / 设备注册表批量）。 默认不执行；设置
 * NIGHT_IM_REDIS_HOST 后手动跑。
 */
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_REDIS_HOST", matches = ".+")
class RedisPresenceRouteLocatorIT {

  private static final long TTL_MS = 10_000;

  private LettuceConnectionFactory factory;
  private StringRedisTemplate redis;
  private RedisPresenceRouteLocator locator;
  private SimpleMeterRegistry meterRegistry;
  private long tenantId;
  private long otherTenantId;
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
    meterRegistry = new SimpleMeterRegistry();
    locator = new RedisPresenceRouteLocator(redis, DispatchProperties.Presence.defaults());
    tenantId = 900_000L + (System.nanoTime() % 100_000L);
    otherTenantId = tenantId + 1L;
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
              PresenceKey.of(tenantId, memberId, "dev-corrupt"),
              PresenceKey.of(tenantId, memberId, "dev-c"),
              PresenceKey.of(tenantId, otherMemberId, "dev-c"),
              PresenceKey.of(otherTenantId, memberId, "dev-c"),
              PresenceKey.memberKeyV2(tenantId, memberId),
              PresenceKey.memberKeyV2(tenantId, otherMemberId),
              PresenceKey.memberKeyV2(otherTenantId, memberId),
              DeviceRegistryKey.of(tenantId, memberId),
              DeviceRegistryKey.of(tenantId, otherMemberId)));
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

  @Test
  void v2SingleReadsMemberHashAndFiltersExpiredFields() {
    RedisPresenceRouteLocator v2 = v2Locator(false);
    long now = System.currentTimeMillis();
    writeV2Route(memberId, "dev-a", "node-a", "conn-a", now + TTL_MS);
    writeV2Route(memberId, "dev-b", "node-b", "conn-b", now + TTL_MS);
    writeV2Route(memberId, "dev-expired", "node-c", "conn-c", now - 1L);
    writeV2Route(otherMemberId, "dev-c", "node-c", "conn-c", now + TTL_MS);

    List<PresenceRoute> routes = v2.findRoutes(tenantId, memberId);

    assertThat(routes)
        .extracting(PresenceRoute::deviceId)
        .containsExactlyInAnyOrder("dev-a", "dev-b");
  }

  @Test
  void v2BatchReturnsStableTruncationAndPartialMarkers() {
    RedisPresenceRouteLocator v2 =
        new RedisPresenceRouteLocator(
            redis,
            new DispatchProperties.Presence(200, 2, PresenceReadMode.V2, true, 200, 0, List.of()),
            new PresenceReadMetrics(meterRegistry));
    long now = System.currentTimeMillis();
    writeV2Route(memberId, "dev-b", "node-b", "conn-b", now + 200L);
    writeV2Route(memberId, "dev-a", "node-a", "conn-a", now + 200L);
    writeV2Route(memberId, "dev-c", "node-c", "conn-c", now + 100L);
    redis.opsForHash().put(PresenceKey.memberKeyV2(tenantId, memberId), "dev-corrupt", "{not-json");

    BatchResult<PresenceRoute> result =
        v2.findRoutesBatch(tenantId, List.of(memberId, otherMemberId));

    assertThat(result.failedMemberIds()).isEmpty();
    assertThat(result.partialMemberIds()).containsExactly(memberId);
    assertThat(result.values().get(otherMemberId)).isEmpty();
    assertThat(result.values().get(memberId))
        .extracting(PresenceRoute::deviceId)
        .containsExactly("dev-a", "dev-b");
  }

  @Test
  void v2IsolatesTenantsWithSameMemberId() {
    RedisPresenceRouteLocator v2 = v2Locator(true);
    long now = System.currentTimeMillis();
    writeV2Route(memberId, "dev-a", "node-a", "conn-a", now + TTL_MS);
    redis
        .opsForHash()
        .put(
            PresenceKey.memberKeyV2(otherTenantId, memberId),
            "dev-other",
            PresenceCodecV2.encode(new PresenceValueV2("node-x", "conn-x", now + TTL_MS)));

    BatchResult<PresenceRoute> result = v2.findRoutesBatch(tenantId, List.of(memberId));

    assertThat(result.values().get(memberId))
        .extracting(PresenceRoute::deviceId)
        .containsExactly("dev-a");
  }

  @Test
  void deviceRegistryBatchKeepsRecentOrderAndLimit() {
    RedisDeviceRegistryReader reader =
        new RedisDeviceRegistryReader(redis, new DispatchProperties.Offline(true, TTL_MS, 10, 2));
    long now = System.currentTimeMillis();
    String key = DeviceRegistryKey.of(tenantId, memberId);
    redis.opsForZSet().add(key, "dev-old", now - 3_000L);
    redis.opsForZSet().add(key, "dev-mid", now - 2_000L);
    redis.opsForZSet().add(key, "dev-new", now - 1_000L);

    BatchResult<String> result =
        reader.findDevicesBatch(tenantId, List.of(memberId, otherMemberId));

    assertThat(result.failedMemberIds()).isEmpty();
    assertThat(result.values().get(memberId)).containsExactly("dev-new", "dev-mid");
    assertThat(result.values().get(otherMemberId)).isEmpty();
  }

  private RedisPresenceRouteLocator v2Locator(boolean batchEnabled) {
    DispatchProperties.Presence properties =
        new DispatchProperties.Presence(
            200, 10, PresenceReadMode.V2, batchEnabled, 200, 0, List.of());
    return new RedisPresenceRouteLocator(redis, properties, new PresenceReadMetrics(meterRegistry));
  }

  private void writeRoute(
      long member, String deviceId, String nodeId, String connectionId, long expireAt) {
    String key = PresenceKey.of(tenantId, member, deviceId);
    redis
        .opsForHash()
        .putAll(
            key,
            Map.of(
                PresenceKey.FIELD_NODE_ID, nodeId,
                PresenceKey.FIELD_CONNECTION_ID, connectionId,
                PresenceKey.FIELD_EXPIRE_AT, Long.toString(expireAt)));
    redis.expire(key, TTL_MS, TimeUnit.MILLISECONDS);
  }

  private void writeV2Route(
      long member, String deviceId, String nodeId, String connectionId, long expireAt) {
    String key = PresenceKey.memberKeyV2(tenantId, member);
    redis
        .opsForHash()
        .put(
            key,
            deviceId,
            PresenceCodecV2.encode(new PresenceValueV2(nodeId, connectionId, expireAt)));
    redis.expire(key, TTL_MS, TimeUnit.MILLISECONDS);
  }

  @Test
  void jointReadHandlesEmptyShardFreshRouteAndRegistryLimits() {
    var members = java.util.stream.LongStream.rangeClosed(1, 100).boxed().toList();
    var reader = new RedisShardReader(redis, 10, 2, new PresenceReadMetrics(meterRegistry));
    var empty = reader.read(tenantId, members);
    assertThat(empty.online()).isEmpty();
    assertThat(empty.devices()).isEmpty();
    writeV2Route(memberId, "phone", "n", "old", System.currentTimeMillis() + TTL_MS);
    writeV2Route(otherMemberId, "expired", "n", "old", System.currentTimeMillis() - 1);
    String key = DeviceRegistryKey.of(tenantId, otherMemberId);
    for (int i = 1; i <= 3; i++) redis.opsForZSet().add(key, "d" + i, i);
    var first = reader.read(tenantId, members);
    assertThat(first.online()).containsOnlyKeys(memberId);
    assertThat(first.online().get(memberId).get(0).connectionId()).isEqualTo("old");
    assertThat(first.devices()).containsOnlyKeys(otherMemberId);
    assertThat(first.devices().get(otherMemberId)).containsExactly("d3", "d2");
    assertThat(reader.read(otherTenantId, members).online()).isEmpty();
    writeV2Route(memberId, "phone", "n", "new", System.currentTimeMillis() + TTL_MS);
    assertThat(reader.read(tenantId, members).online().get(memberId).get(0).connectionId())
        .isEqualTo("new");
    assertThat(
            reader.read(tenantId, java.util.stream.LongStream.rangeClosed(1, 101).boxed().toList()))
        .isNull();
    // 注册设备上限配置超过 100 台时不启用联合读，回退原分批读取。
    assertThat(
            new RedisShardReader(redis, 10, 101, PresenceReadMetrics.noop())
                .read(tenantId, List.of(memberId)))
        .isNull();
  }

  @Test
  void jointReadSuppressesOfflineForCorruptAndTruncatedPresence() {
    var reader = new RedisShardReader(redis, 1, 2, PresenceReadMetrics.noop());
    var members = List.of(memberId, otherMemberId);
    for (long id : members) {
      redis.opsForZSet().add(DeviceRegistryKey.of(tenantId, id), "d", 1);
      writeV2Route(id, "phone", "n", "live", System.currentTimeMillis() + TTL_MS);
    }
    redis.opsForHash().put(PresenceKey.memberKeyV2(tenantId, memberId), "broken", "bad");
    writeV2Route(otherMemberId, "laptop", "n", "second", System.currentTimeMillis() + TTL_MS);
    var snapshot = reader.read(tenantId, members);
    assertThat(snapshot.partial()).containsExactlyInAnyOrder(memberId, otherMemberId);
    assertThat(snapshot.devices()).isEmpty();
    assertThat(snapshot.online().get(memberId)).hasSize(1);
    assertThat(snapshot.online().get(otherMemberId)).hasSize(1);
  }

  @Test
  void jointReadIsolatesWrongTypeKeysAndKeepsHealthyRoutes() {
    var reader = new RedisShardReader(redis, 10, 20, PresenceReadMetrics.noop());
    redis.opsForValue().set(PresenceKey.memberKeyV2(tenantId, memberId), "bad");
    redis.opsForZSet().add(DeviceRegistryKey.of(tenantId, memberId), "must-skip", 1);
    redis.opsForValue().set(DeviceRegistryKey.of(tenantId, otherMemberId), "bad");
    writeV2Route(otherMemberId, "phone", "n", "live", System.currentTimeMillis() + TTL_MS);
    var snapshot = reader.read(tenantId, List.of(memberId, otherMemberId));
    assertThat(snapshot.failed()).containsExactly(memberId);
    assertThat(snapshot.deviceErrors()).containsExactly(otherMemberId);
    assertThat(snapshot.devices()).isEmpty();
    assertThat(snapshot.online()).containsOnlyKeys(otherMemberId);
  }

  @Test
  void oversizedHashRequestsPipelineFallback() {
    var reader = new RedisShardReader(redis, 10, 20, PresenceReadMetrics.noop());
    String key = PresenceKey.memberKeyV2(tenantId, memberId);
    Map<String, String> large = new java.util.HashMap<>();
    for (int i = 0; i < 129; i++) large.put("device" + i, "bad");
    redis.opsForHash().putAll(key, large);
    assertThat(reader.read(tenantId, List.of(memberId))).isNull();
    assertThat(reader.read(tenantId, List.of(otherMemberId))).isNotNull();
  }
}
