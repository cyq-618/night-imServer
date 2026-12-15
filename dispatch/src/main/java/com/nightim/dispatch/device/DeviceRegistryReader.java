package com.nightim.dispatch.device;

import com.nightim.dispatch.presence.BatchResult;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 读取成员最近认证过的设备列表，用于判断哪些设备不在线、需要写离线副本。 读失败只影响离线补建，不影响本轮实时推送。 */
public interface DeviceRegistryReader {

  /** 返回成员最近认证过的设备 ID（最近认证倒序）；读失败抛异常由调用方降级。 */
  List<String> findDevices(long tenantId, long memberId);

  /**
   * 批量读取一批成员最近认证过的设备 ID。默认实现逐成员调用 {@link #findDevices} 兼容旧实现； 生产 Redis 实现必须重写为真实批量查询（Pipeline
   * ZREVRANGE），保持倒序与数量限制。
   */
  default BatchResult<String> findDevicesBatch(long tenantId, List<Long> memberIds) {
    Map<Long, List<String>> values = new LinkedHashMap<>();
    Set<Long> failed = new LinkedHashSet<>();
    if (memberIds != null) {
      for (Long memberId : memberIds) {
        if (memberId == null) {
          continue;
        }
        try {
          values.put(memberId, findDevices(tenantId, memberId));
        } catch (RuntimeException e) {
          failed.add(memberId);
        }
      }
    }
    return new BatchResult<>(values, failed, Set.of());
  }
}
