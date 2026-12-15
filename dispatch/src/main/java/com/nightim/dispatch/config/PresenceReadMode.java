package com.nightim.dispatch.config;

/** Dispatch 读取 Presence 的模式：V1 仅旧扫描；V2 仅成员 Hash；CANARY 按租户名单在两者间选择；SHADOW 以 V1 实际投递并抽样对照 V2。 */
public enum PresenceReadMode {
  /** 旧版单设备 Key 扫描（Legacy 路径）。 */
  V1,
  /** 成员级 Hash 直接读取（单查 HGETALL / 批量 Pipeline）。 */
  V2,
  /** 命中 v2-tenant-ids 的租户读 V2，其余仍读 V1。 */
  CANARY,
  /** 实际投递走 V1，按 shadow-permille 抽样读 V2 做差异对照。 */
  SHADOW
}
