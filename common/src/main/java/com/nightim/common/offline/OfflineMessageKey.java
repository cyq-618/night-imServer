package com.nightim.common.offline;

/**
 * 设备维度离线消息 Key。按 device + conversation 分桶，ZSET 成员是 {@link OfflineMessage} 的 JSON，score 是会话内 seq。
 *
 * <p>离线副本是可丢缓存，可从 im_message 权威正文回源重建；不能当作消息历史唯一存储。
 */
public final class OfflineMessageKey {

  private static final String PREFIX = "nightim:offline:v1:";

  /** 创建 Key 工具。 */
  private OfflineMessageKey() {}

  /** 按租户、成员、设备与会话拼出离线 Key。 */
  public static String of(long tenantId, long memberId, String deviceId, long conversationId) {
    return PREFIX + tenantId + ':' + memberId + ':' + deviceId + ':' + conversationId;
  }
}
