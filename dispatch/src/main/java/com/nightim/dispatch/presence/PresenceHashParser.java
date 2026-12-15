package com.nightim.dispatch.presence;

import com.nightim.common.presence.PresenceCodecV2;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.presence.PresenceValueV2;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * V2 成员 Hash 的纯解析器：把 HGETALL 结果转成有效在线路由列表。
 *
 * <p>规则：字段完整且 expire_at > nowMs 才算在线（等于当前时间已失效）；先过滤过期与非法项，再按 expire_at 降序、deviceId 升序稳定截取
 * maxDevicesPerMember 台；存在损坏字段或触发截断时标记 partial。
 */
public final class PresenceHashParser {

  /** 单成员解析结果。 */
  public record ParsedMember(
      /** 成员 ID。 */
      long memberId,
      /** 过滤、排序并截断后的有效路由。 */
      List<PresenceRoute> routes,
      /** 已过期的 Field 数。 */
      int expired,
      /** 损坏或字段不完整的 Field 数。 */
      int corrupt,
      /** 有效路由数是否超过投递上限而被截断。 */
      boolean truncated) {

    /** 结果是否不完整（存在损坏字段或截断）。 */
    public boolean partial() {
      return corrupt > 0 || truncated;
    }
  }

  /** 工具类禁止实例化。 */
  private PresenceHashParser() {}

  /** 解析一个成员 Hash 的全部 Field。 */
  public static ParsedMember parse(
      long tenantId,
      long memberId,
      Map<String, String> fields,
      long nowMs,
      int maxDevicesPerMember) {
    int expired = 0;
    int corrupt = 0;
    List<PresenceRoute> candidates = new ArrayList<>();
    if (fields != null) {
      for (Map.Entry<String, String> entry : fields.entrySet()) {
        String deviceId = entry.getKey();
        if (deviceId == null || deviceId.isEmpty()) {
          corrupt++;
          continue;
        }
        Optional<PresenceValueV2> decoded = PresenceCodecV2.decode(entry.getValue());
        if (decoded.isEmpty()) {
          corrupt++;
          continue;
        }
        PresenceValueV2 value = decoded.get();
        if (value.expireAt() <= nowMs) {
          expired++;
          continue;
        }
        candidates.add(
            new PresenceRoute(
                tenantId,
                memberId,
                deviceId,
                value.nodeId(),
                value.connectionId(),
                value.expireAt()));
      }
    }
    candidates.sort(
        Comparator.comparingLong(PresenceRoute::expireAt)
            .reversed()
            .thenComparing(PresenceRoute::deviceId));
    int limit = Math.max(1, maxDevicesPerMember);
    boolean truncated = candidates.size() > limit;
    List<PresenceRoute> routes =
        truncated ? List.copyOf(candidates.subList(0, limit)) : List.copyOf(candidates);
    return new ParsedMember(memberId, routes, expired, corrupt, truncated);
  }
}
