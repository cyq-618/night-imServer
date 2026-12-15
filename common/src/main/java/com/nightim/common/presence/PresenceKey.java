package com.nightim.common.presence;

/**
 * Presence Key 与字段约定。Connect 写入、Dispatch 查询共用，避免两侧各写一套格式。 一个 tenant + member + device
 * 只保留一条当前路由；同设备新连接注册会覆盖旧连接， 旧连接只能续期/清理自己的记录，不能动新连接。
 */
public final class PresenceKey {

  public static final String FIELD_NODE_ID = "node_id";
  public static final String FIELD_CONNECTION_ID = "connection_id";
  public static final String FIELD_EXPIRE_AT = "expire_at";

  private static final String PREFIX = "nightim:presence:";
  private static final String PREFIX_V2 = PREFIX + "v2:";

  /** 创建 Key 工具。 */
  private PresenceKey() {}

  /** 按租户、成员与设备拼出 Presence Key；仅 V1 单设备路由使用。 */
  public static String of(long tenantId, long memberId, String deviceId) {
    return PREFIX + tenantId + ':' + memberId + ':' + deviceId;
  }

  /** 成员级 Presence Hash Key（V2）；Field 为完整 deviceId，不拼接设备后缀。 */
  public static String memberKeyV2(long tenantId, long memberId) {
    return PREFIX_V2 + tenantId + ':' + memberId;
  }

  /** 成员全部在线设备的扫描模式。Dispatch 用 SCAN 而不是 KEYS，避免阻塞 Redis。 */
  public static String pattern(long tenantId, long memberId) {
    return PREFIX + tenantId + ':' + memberId + ":*";
  }

  /** 从已匹配 {@link #pattern(long, long)} 的 Key 还原设备 ID；不符合前缀返回 null。 */
  public static String deviceIdOf(String key, long tenantId, long memberId) {
    String prefix = PREFIX + tenantId + ':' + memberId + ':';
    if (key == null || !key.startsWith(prefix)) {
      return null;
    }
    String deviceId = key.substring(prefix.length());
    return deviceId.isEmpty() ? null : deviceId;
  }
}
