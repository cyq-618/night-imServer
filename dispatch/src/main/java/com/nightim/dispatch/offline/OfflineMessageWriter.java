package com.nightim.dispatch.offline;

import com.nightim.common.offline.OfflineMessage;
import java.util.List;

/** 离线副本写入边界。把"是否开启、失败隔离、告警限流、指标"从投递编排中拆出来， PushDispatcher 只关心送达判定，不再直接依赖 Redis 存储细节。 */
public interface OfflineMessageWriter {

  /** 离线写入是否启用。关闭时调用方不应读取设备注册表，也不应统计失败。 */
  boolean enabled();

  /**
   * 写入单设备离线副本。
   *
   * @return true 表示已写入；false 表示未开启或写入失败（失败已记录指标与节流告警）
   */
  boolean write(long tenantId, long memberId, String deviceId, OfflineMessage message);

  /** 未开启批写时保留原单设备调用与计时。 */
  default boolean batched() {
    return false;
  }

  /** 批量返回与 requests 等长的结果，顺序与请求一一对应。 */
  default List<OfflineCopy.Result> writeBatch(List<OfflineCopy> requests) {
    return requests.stream()
        .map(
            c ->
                write(c.tenantId(), c.memberId(), c.deviceId(), c.message())
                    ? OfflineCopy.Result.SAVED
                    : OfflineCopy.Result.FAILED)
        .toList();
  }
}
