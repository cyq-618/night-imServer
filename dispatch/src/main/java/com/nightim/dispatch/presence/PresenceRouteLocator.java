package com.nightim.dispatch.presence;

import com.nightim.common.presence.PresenceRoute;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 查询目标成员当前在线的设备与 Connect 节点。只读 Presence，不查群成员表。 */
public interface PresenceRouteLocator {

  /** 返回目标成员当前在线的设备与节点；无在线设备返回空列表。 */
  List<PresenceRoute> findRoutes(long tenantId, long memberId);

  /**
   * 批量查询一批成员的在线路由。默认实现逐成员调用 {@link #findRoutes} 兼容旧实现（如测试替身）； 生产 Redis 实现必须重写为真实批量查询，且不得在 V2
   * 路径落回逐个调用循环。
   */
  default BatchResult<PresenceRoute> findRoutesBatch(long tenantId, List<Long> memberIds) {
    Map<Long, List<PresenceRoute>> values = new LinkedHashMap<>();
    Set<Long> failed = new LinkedHashSet<>();
    if (memberIds != null) {
      for (Long memberId : memberIds) {
        if (memberId == null) {
          continue;
        }
        try {
          values.put(memberId, findRoutes(tenantId, memberId));
        } catch (RuntimeException e) {
          failed.add(memberId);
        }
      }
    }
    return new BatchResult<>(values, failed, Set.of());
  }
}
