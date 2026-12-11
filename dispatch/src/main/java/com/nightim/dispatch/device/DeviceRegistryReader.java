package com.nightim.dispatch.device;

import java.util.List;

/** 读取成员最近认证过的设备列表，用于判断哪些设备不在线、需要写离线副本。 读失败只影响离线补建，不影响本轮实时推送。 */
public interface DeviceRegistryReader {

  /** 返回成员最近认证过的设备 ID；读失败抛异常由调用方降级。 */
  List<String> findDevices(long tenantId, long memberId);
}
