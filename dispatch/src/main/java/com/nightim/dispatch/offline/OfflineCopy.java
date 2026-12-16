package com.nightim.dispatch.offline;

import com.nightim.common.offline.OfflineMessage;

/** 分片内共享正文，目标按租户、成员和设备分别保留。 */
public record OfflineCopy(long tenantId, long memberId, String deviceId, OfflineMessage message) {
  public enum Result {
    SAVED,
    FAILED,
    UNKNOWN
  }
}
