package com.nightim.dispatch.presence;

import com.nightim.common.presence.PresenceKey;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.config.PresenceReadMode;
import com.nightim.dispatch.metrics.PresenceReadMetrics;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Dispatch 的 Redis Presence 路由查询器。
 *
 * <p>V2 路径使用成员级 Hash：单查 HGETALL、批量用 Pipeline 对每个成员发一条 HGETALL，绝不使用 SCAN / KEYS / HSCAN。 V1
 * 旧扫描实现被隔离在 {@link LegacyPresenceScanner}，仅在读取模式为 V1、SHADOW 或 CANARY 未命中时使用。 SHADOW
 * 只做对照读取与差异计数，实际投递始终使用 V1 结果。
 */
public class RedisPresenceRouteLocator implements PresenceRouteLocator {

  private static final Logger log = LoggerFactory.getLogger(RedisPresenceRouteLocator.class);

  private static final String PATH_V1 = "v1_scan";
  private static final String PATH_V2_SINGLE = "v2_single";
  private static final String PATH_V2_BATCH = "v2_batch";
  private static final String PATH_SHADOW = "shadow";

  private final StringRedisTemplate redis;
  private final DispatchProperties.Presence properties;
  private final PresenceReadMetrics metrics;
  private final LegacyPresenceScanner legacy;

  /** 创建不带指标记录的 Redis Presence 路由查询器。 */
  public RedisPresenceRouteLocator(
      StringRedisTemplate redis, DispatchProperties.Presence properties) {
    this(redis, properties, PresenceReadMetrics.noop());
  }

  /** 创建带读取模式、批量与影子对照配置的 Redis Presence 路由查询器。 */
  public RedisPresenceRouteLocator(
      StringRedisTemplate redis,
      DispatchProperties.Presence properties,
      PresenceReadMetrics metrics) {
    this.redis = redis;
    this.properties = properties == null ? DispatchProperties.Presence.defaults() : properties;
    this.metrics = metrics == null ? PresenceReadMetrics.noop() : metrics;
    this.legacy =
        new LegacyPresenceScanner(
            redis, this.properties.scanCount(), this.properties.maxDevicesPerMember());
  }

  /** 单成员读取：按读取模式与租户选择 V2 成员 Hash 或 V1 旧扫描；SHADOW 额外抽样对照 V2。 */
  @Override
  public List<PresenceRoute> findRoutes(long tenantId, long memberId) {
    if (properties.readsV2(tenantId)) {
      return readV2Single(tenantId, memberId, PATH_V2_SINGLE);
    }
    List<PresenceRoute> routes = readV1Single(tenantId, memberId);
    if (properties.readMode() == PresenceReadMode.SHADOW) {
      shadowSingle(tenantId, memberId, routes);
    }
    return routes;
  }

  /** 批量读取：V2 使用 Pipeline HGETALL，V1 隔离回 Legacy 扫描；SHADOW 仅对抽样成员做 V2 对照。 */
  @Override
  public BatchResult<PresenceRoute> findRoutesBatch(long tenantId, List<Long> memberIds) {
    if (memberIds == null || memberIds.isEmpty()) {
      return new BatchResult<>(Map.of(), Set.of(), Set.of());
    }
    if (properties.readsV2(tenantId)) {
      return readV2Batch(tenantId, memberIds, PATH_V2_BATCH);
    }
    BatchResult<PresenceRoute> result = readV1Batch(tenantId, memberIds);
    if (properties.readMode() == PresenceReadMode.SHADOW) {
      shadowBatch(tenantId, memberIds, result);
    }
    return result;
  }

  /** 单成员 V2 读取：HGETALL 成员 Hash 后按 Field 解析。 */
  private List<PresenceRoute> readV2Single(long tenantId, long memberId, String path) {
    long start = System.nanoTime();
    try {
      Map<Object, Object> raw =
          redis.opsForHash().entries(PresenceKey.memberKeyV2(tenantId, memberId));
      long parseStart = System.nanoTime();
      PresenceHashParser.ParsedMember parsed =
          PresenceHashParser.parse(
              tenantId,
              memberId,
              toFields(raw),
              System.currentTimeMillis(),
              properties.maxDevicesPerMember());
      metrics.parse(path, System.nanoTime() - parseStart);
      metrics.routeLookup(
          path,
          1,
          parsed.routes().size(),
          parsed.expired(),
          parsed.corrupt(),
          parsed.truncated() ? 1 : 0,
          parsed.partial() ? 1 : 0,
          0,
          System.nanoTime() - start);
      if (parsed.truncated()) {
        log.warn(
            "Presence V2 routes truncated: tenantId={}, memberId={}, limit={}",
            tenantId,
            memberId,
            properties.maxDevicesPerMember());
      }
      return parsed.routes();
    } catch (RuntimeException e) {
      metrics.routeLookupFailure(path, 1, System.nanoTime() - start);
      throw e;
    }
  }

  /** 单成员 V1 读取：委托隔离的 Legacy 扫描器。 */
  private List<PresenceRoute> readV1Single(long tenantId, long memberId) {
    long start = System.nanoTime();
    try {
      List<PresenceRoute> routes = legacy.findRoutes(tenantId, memberId);
      metrics.routeLookup(PATH_V1, 1, routes.size(), 0, 0, 0, 0, 0, System.nanoTime() - start);
      return routes;
    } catch (RuntimeException e) {
      metrics.routeLookupFailure(PATH_V1, 1, System.nanoTime() - start);
      throw e;
    }
  }

  /** 批量 V1 读取：逐成员委托 Legacy 扫描并隔离失败成员。 */
  private BatchResult<PresenceRoute> readV1Batch(long tenantId, List<Long> memberIds) {
    long start = System.nanoTime();
    Map<Long, List<PresenceRoute>> values = new LinkedHashMap<>();
    Set<Long> failed = new LinkedHashSet<>();
    int returned = 0;
    for (Long memberId : memberIds) {
      if (memberId == null) {
        continue;
      }
      try {
        List<PresenceRoute> routes = legacy.findRoutes(tenantId, memberId);
        values.put(memberId, routes);
        returned += routes.size();
      } catch (RuntimeException e) {
        failed.add(memberId);
      }
    }
    metrics.routeLookup(
        PATH_V1, memberIds.size(), returned, 0, 0, 0, 0, failed.size(), System.nanoTime() - start);
    return new BatchResult<>(values, failed, Set.of());
  }

  /** 批量 V2 读取：一次 Pipeline 对列表每项发一条 HGETALL，按下标绑定结果并隔离失败成员。 */
  private BatchResult<PresenceRoute> readV2Batch(long tenantId, List<Long> memberIds, String path) {
    long start = System.nanoTime();
    List<Object> rawResults;
    try {
      rawResults =
          redis.executePipelined(
              (RedisCallback<Object>)
                  connection -> {
                    for (Long memberId : memberIds) {
                      connection
                          .hashCommands()
                          .hGetAll(rawKey(PresenceKey.memberKeyV2(tenantId, memberId)));
                    }
                    return null;
                  });
    } catch (RuntimeException e) {
      metrics.routeLookupFailure(path, memberIds.size(), System.nanoTime() - start);
      log.warn(
          "Presence V2 batch lookup failed: tenantId={}, members={}, path={}, error={}",
          tenantId,
          memberIds.size(),
          path,
          e.toString());
      return new BatchResult<>(Map.of(), new LinkedHashSet<>(memberIds), Set.of());
    }
    if (rawResults == null || rawResults.size() != memberIds.size()) {
      metrics.routeLookupFailure(path, memberIds.size(), System.nanoTime() - start);
      log.warn(
          "Presence V2 batch result size mismatch: tenantId={}, expected={}, actual={}, path={}",
          tenantId,
          memberIds.size(),
          rawResults == null ? null : rawResults.size(),
          path);
      return new BatchResult<>(Map.of(), new LinkedHashSet<>(memberIds), Set.of());
    }

    Map<Long, List<PresenceRoute>> values = new LinkedHashMap<>();
    Set<Long> failed = new LinkedHashSet<>();
    Set<Long> partial = new LinkedHashSet<>();
    int returned = 0;
    int expired = 0;
    int corrupt = 0;
    int truncated = 0;
    long parseNanos = 0L;
    long nowMs = System.currentTimeMillis();
    for (int index = 0; index < memberIds.size(); index++) {
      Long memberId = memberIds.get(index);
      if (memberId == null) {
        continue;
      }
      try {
        long parseStart = System.nanoTime();
        Map<String, String> fields = toFields(rawResults.get(index));
        PresenceHashParser.ParsedMember parsed =
            PresenceHashParser.parse(
                tenantId, memberId, fields, nowMs, properties.maxDevicesPerMember());
        parseNanos += System.nanoTime() - parseStart;
        values.put(memberId, parsed.routes());
        if (parsed.partial()) {
          partial.add(memberId);
        }
        returned += parsed.routes().size();
        expired += parsed.expired();
        corrupt += parsed.corrupt();
        if (parsed.truncated()) {
          truncated++;
        }
      } catch (RuntimeException e) {
        failed.add(memberId);
        log.warn(
            "Presence V2 batch member parse failed: tenantId={}, memberId={}, path={}, error={}",
            tenantId,
            memberId,
            path,
            e.toString());
      }
    }
    metrics.routeLookup(
        path,
        memberIds.size(),
        returned,
        expired,
        corrupt,
        truncated,
        partial.size(),
        failed.size(),
        System.nanoTime() - start);
    metrics.parse(path, parseNanos);
    if (truncated > 0) {
      log.warn(
          "Presence V2 batch truncated: tenantId={}, members={}, limit={}, path={}",
          tenantId,
          truncated,
          properties.maxDevicesPerMember(),
          path);
    }
    return new BatchResult<>(values, failed, partial);
  }

  /** 单成员影子对照：确定性抽样后读 V2 并与实际 V1 结果比较。 */
  private void shadowSingle(long tenantId, long memberId, List<PresenceRoute> actual) {
    if (!ShadowSampler.sampled(tenantId, memberId, properties.shadowPermille())) {
      return;
    }
    metrics.shadow("sampled");
    List<PresenceRoute> shadow;
    try {
      shadow = readV2Single(tenantId, memberId, PATH_SHADOW);
    } catch (RuntimeException e) {
      metrics.shadow("failed");
      log.warn(
          "Presence shadow lookup failed: tenantId={}, memberId={}, error={}",
          tenantId,
          memberId,
          e.toString());
      return;
    }
    recordShadowComparison(tenantId, memberId, actual, shadow);
  }

  /** 批量影子对照：只对抽样成员发一组 V2 Pipeline，按成员比较设备/节点/连接 ID。 */
  private void shadowBatch(long tenantId, List<Long> memberIds, BatchResult<PresenceRoute> actual) {
    List<Long> sampled = new ArrayList<>();
    for (Long memberId : memberIds) {
      if (memberId != null
          && ShadowSampler.sampled(tenantId, memberId, properties.shadowPermille())) {
        sampled.add(memberId);
      }
    }
    if (sampled.isEmpty()) {
      return;
    }
    BatchResult<PresenceRoute> shadow = readV2Batch(tenantId, sampled, PATH_SHADOW);
    for (Long memberId : sampled) {
      metrics.shadow("sampled");
      if (actual.failedMemberIds().contains(memberId)
          || shadow.failedMemberIds().contains(memberId)) {
        metrics.shadow("failed");
        continue;
      }
      recordShadowComparison(
          tenantId,
          memberId,
          actual.values().getOrDefault(memberId, List.of()),
          shadow.values().getOrDefault(memberId, List.of()));
    }
  }

  /** 比较两套结果的有效设备、节点与连接 ID（不比较 JSON 文本或绝对过期时间）。 */
  private void recordShadowComparison(
      long tenantId, long memberId, List<PresenceRoute> actual, List<PresenceRoute> shadow) {
    if (routeKeys(actual).equals(routeKeys(shadow))) {
      metrics.shadow("match");
      return;
    }
    metrics.shadow("diff");
    log.warn(
        "Presence shadow mismatch: tenantId={}, memberId={}, v1={}, v2={}",
        tenantId,
        memberId,
        describe(actual),
        describe(shadow));
  }

  /** 提取路由的有效标识集合：deviceId + nodeId + connectionId。 */
  private static Set<String> routeKeys(List<PresenceRoute> routes) {
    Set<String> keys = new HashSet<>();
    for (PresenceRoute route : routes) {
      keys.add(route.deviceId() + '\u0000' + route.nodeId() + '\u0000' + route.connectionId());
    }
    return keys;
  }

  /** 生成用于差异日志的稳定描述。 */
  private static String describe(List<PresenceRoute> routes) {
    List<String> parts = new ArrayList<>(routes.size());
    for (PresenceRoute route : routes) {
      parts.add(route.deviceId() + '@' + route.nodeId() + '/' + route.connectionId());
    }
    parts.sort(String::compareTo);
    return parts.toString();
  }

  /** 把 raw Hash 结果统一转成 String→String；兼容 byte[] 与已反序列化字符串两种形态。 */
  private static Map<String, String> toFields(Object raw) {
    if (!(raw instanceof Map<?, ?> map) || map.isEmpty()) {
      return Map.of();
    }
    Map<String, String> fields = new LinkedHashMap<>(map.size());
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      String key = toText(entry.getKey());
      String value = toText(entry.getValue());
      if (key != null && value != null) {
        fields.put(key, value);
      }
    }
    return fields;
  }

  /** 把 byte[] 或字符串转成 UTF-8 文本。 */
  private static String toText(Object raw) {
    if (raw == null) {
      return null;
    }
    if (raw instanceof byte[] bytes) {
      return new String(bytes, StandardCharsets.UTF_8);
    }
    return raw.toString();
  }

  /** 以 UTF-8 编码 Key 字节。 */
  private static byte[] rawKey(String key) {
    return key.getBytes(StandardCharsets.UTF_8);
  }
}
