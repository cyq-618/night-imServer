package com.nightim.dispatch.offline;

import com.nightim.common.offline.OfflineMessage;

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
}
