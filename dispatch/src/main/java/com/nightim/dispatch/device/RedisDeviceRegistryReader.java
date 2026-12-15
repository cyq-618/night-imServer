package com.nightim.dispatch.device;

import com.nightim.common.device.DeviceRegistryKey;
import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.metrics.PresenceReadMetrics;
import com.nightim.dispatch.presence.BatchResult;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
 * 设备注册表读取：ZSET 反转按最近认证时间倒序取前 N 台。
 *
 * <p>Key 由 Connect 在 AUTH 时写入，Dispatch 只读不写；批量读取用 Pipeline 对每个成员发一条 ZREVRANGE，保持倒序与数量限制。
 */
public class RedisDeviceRegistryReader implements DeviceRegistryReader {

  private static final Logger log = LoggerFactory.getLogger(RedisDeviceRegistryReader.class);

  private static final String PATH_SINGLE = "single";
  private static final String PATH_BATCH = "batch";

  private final StringRedisTemplate redis;
  private final DispatchProperties.Offline properties;
  private final PresenceReadMetrics metrics;

  /** 创建不带指标记录的 Redis 设备注册表读取器。 */
  public RedisDeviceRegistryReader(
      StringRedisTemplate redis, DispatchProperties.Offline properties) {
    this(redis, properties, PresenceReadMetrics.noop());
  }

  /** 创建带指标记录的 Redis 设备注册表读取器。 */
  public RedisDeviceRegistryReader(
      StringRedisTemplate redis,
      DispatchProperties.Offline properties,
      PresenceReadMetrics metrics) {
    this.redis = redis;
    this.properties = properties;
    this.metrics = metrics == null ? PresenceReadMetrics.noop() : metrics;
  }

  /** 按最近认证时间倒序取最多 N 台设备，无数据返回空列表。 */
  @Override
  public List<String> findDevices(long tenantId, long memberId) {
    long start = System.nanoTime();
    try {
      Set<String> devices =
          redis
              .opsForZSet()
              .reverseRange(
                  DeviceRegistryKey.of(tenantId, memberId),
                  0,
                  properties.maxDevicesPerMember() - 1);
      List<String> result = devices == null ? List.of() : List.copyOf(devices);
      metrics.deviceLookup(PATH_SINGLE, 1, result.size(), 0, System.nanoTime() - start);
      return result;
    } catch (RuntimeException e) {
      metrics.deviceLookupFailure(PATH_SINGLE, 1, System.nanoTime() - start);
      throw e;
    }
  }

  /** 批量读取设备注册表：一次 Pipeline 对列表每项发一条 ZREVRANGE，按下标绑定结果并隔离失败成员。 */
  @Override
  public BatchResult<String> findDevicesBatch(long tenantId, List<Long> memberIds) {
    if (memberIds == null || memberIds.isEmpty()) {
      return new BatchResult<>(Map.of(), Set.of(), Set.of());
    }
    long start = System.nanoTime();
    long maxIndex = properties.maxDevicesPerMember() - 1L;
    List<Object> rawResults;
    try {
      rawResults =
          redis.executePipelined(
              (RedisCallback<Object>)
                  connection -> {
                    for (Long memberId : memberIds) {
                      connection
                          .zSetCommands()
                          .zRevRange(
                              DeviceRegistryKey.of(tenantId, memberId)
                                  .getBytes(StandardCharsets.UTF_8),
                              0,
                              maxIndex);
                    }
                    return null;
                  });
    } catch (RuntimeException e) {
      metrics.deviceLookupFailure(PATH_BATCH, memberIds.size(), System.nanoTime() - start);
      log.warn(
          "Device registry batch lookup failed: tenantId={}, members={}, error={}",
          tenantId,
          memberIds.size(),
          e.toString());
      return new BatchResult<>(Map.of(), new LinkedHashSet<>(memberIds), Set.of());
    }
    if (rawResults == null || rawResults.size() != memberIds.size()) {
      metrics.deviceLookupFailure(PATH_BATCH, memberIds.size(), System.nanoTime() - start);
      log.warn(
          "Device registry batch result size mismatch: tenantId={}, expected={}, actual={}",
          tenantId,
          memberIds.size(),
          rawResults == null ? null : rawResults.size());
      return new BatchResult<>(Map.of(), new LinkedHashSet<>(memberIds), Set.of());
    }
    Map<Long, List<String>> values = new LinkedHashMap<>();
    Set<Long> failed = new LinkedHashSet<>();
    int deviceCount = 0;
    for (int index = 0; index < memberIds.size(); index++) {
      Long memberId = memberIds.get(index);
      if (memberId == null) {
        continue;
      }
      try {
        List<String> devices = toDeviceList(rawResults.get(index));
        values.put(memberId, devices);
        deviceCount += devices.size();
      } catch (RuntimeException e) {
        failed.add(memberId);
        log.warn(
            "Device registry batch member parse failed: tenantId={}, memberId={}, error={}",
            tenantId,
            memberId,
            e.toString());
      }
    }
    metrics.deviceLookup(
        PATH_BATCH, memberIds.size(), deviceCount, failed.size(), System.nanoTime() - start);
    return new BatchResult<>(values, failed, Set.of());
  }

  /** 把 Pipeline 单个 ZREVRANGE 结果转成倒序设备列表；兼容 byte[] 与字符串元素。 */
  private static List<String> toDeviceList(Object raw) {
    if (raw == null) {
      return List.of();
    }
    if (!(raw instanceof Iterable<?> iterable)) {
      throw new IllegalStateException("Unexpected ZREVRANGE result type: " + raw.getClass());
    }
    List<String> devices = new ArrayList<>();
    for (Object item : iterable) {
      if (item == null) {
        continue;
      }
      if (item instanceof byte[] bytes) {
        devices.add(new String(bytes, StandardCharsets.UTF_8));
      } else {
        devices.add(item.toString());
      }
    }
    return List.copyOf(devices);
  }
}
