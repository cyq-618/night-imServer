package com.nightim.dispatch.presence;

import com.nightim.common.presence.PresenceKey;
import com.nightim.common.presence.PresenceRoute;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * V1 旧路由的扫描实现（隔离的 Legacy 路径）。
 *
 * <p>按 tenant + member 用 SCAN 遍历该成员的全部单设备 Key，再逐个 HGETALL。仅当 Dispatch 读取模式为 V1/SHADOW/CANARY
 * 未命中租户时使用；V2 读取路径禁止调用本类。Presence 是路由缓存，读失败由调用方按「本轮不推送、后续同步补齐」处理。
 */
public final class LegacyPresenceScanner {

  private static final Logger log = LoggerFactory.getLogger(LegacyPresenceScanner.class);

  private final StringRedisTemplate redis;
  private final int scanCount;
  private final int maxDevicesPerMember;

  /** 创建 V1 旧路由扫描器。 */
  public LegacyPresenceScanner(StringRedisTemplate redis, int scanCount, int maxDevicesPerMember) {
    this.redis = redis;
    this.scanCount = scanCount;
    this.maxDevicesPerMember = maxDevicesPerMember;
  }

  /** SCAN 该成员全部在线设备，超过上限截断；Redis 异常向上抛由调用方降级。 */
  public List<PresenceRoute> findRoutes(long tenantId, long memberId) {
    String pattern = PresenceKey.pattern(tenantId, memberId);
    ScanOptions options = ScanOptions.scanOptions().match(pattern).count(scanCount).build();
    List<PresenceRoute> routes = new ArrayList<>();
    try (Cursor<String> cursor = redis.scan(options)) {
      while (cursor.hasNext()) {
        if (routes.size() >= maxDevicesPerMember) {
          log.warn(
              "Presence scan truncated: tenantId={}, memberId={}, limit={}",
              tenantId,
              memberId,
              maxDevicesPerMember);
          break;
        }
        PresenceRoute route = route(cursor.next(), tenantId, memberId);
        if (route != null) {
          routes.add(route);
        }
      }
    }
    return routes;
  }

  /** 解析单个 V1 Presence Key；缺 node/connection 或已过期时返回 null 跳过。 */
  private PresenceRoute route(String key, long tenantId, long memberId) {
    String deviceId = PresenceKey.deviceIdOf(key, tenantId, memberId);
    if (deviceId == null) {
      return null;
    }
    Map<Object, Object> values = redis.opsForHash().entries(key);
    Object node = values.get(PresenceKey.FIELD_NODE_ID);
    Object connection = values.get(PresenceKey.FIELD_CONNECTION_ID);
    if (node == null || connection == null) {
      return null;
    }
    // V1 的过期以 Key TTL 为权威；这里按 expire_at 过滤只是为了规避扫描到临界过期值。
    long expireAt = parseLong(values.get(PresenceKey.FIELD_EXPIRE_AT));
    if (expireAt > 0 && expireAt < System.currentTimeMillis()) {
      return null;
    }
    return new PresenceRoute(
        tenantId, memberId, deviceId, node.toString(), connection.toString(), expireAt);
  }

  /** 解析长整数，缺失或非法时返回 0。 */
  private static long parseLong(Object value) {
    if (value == null) {
      return 0L;
    }
    try {
      return Long.parseLong(value.toString());
    } catch (NumberFormatException e) {
      return 0L;
    }
  }
}
