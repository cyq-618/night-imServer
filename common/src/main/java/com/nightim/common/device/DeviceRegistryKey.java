package com.nightim.common.device;

/**
 * 成员已知设备注册表 Key。Connect 在认证成功时写入，Dispatch 读取后为离线设备 补建离线缓存。ZSET 成员为 device_id，score 为最近一次认证时间。
 *
 * <p>该表只用于"这台设备存在过、需要离线补建"，不是在线状态；在线状态只看 Presence。
 */
public final class DeviceRegistryKey {

  private static final String PREFIX = "nightim:devices:";

  /** 创建 Key 工具。 */
  private DeviceRegistryKey() {}

  /** 按租户与成员拼出设备注册表 Key。 */
  public static String of(long tenantId, long memberId) {
    return PREFIX + tenantId + ':' + memberId;
  }
}
