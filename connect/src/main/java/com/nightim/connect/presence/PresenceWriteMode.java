package com.nightim.connect.presence;

/** Connect 的 Presence 写入模式：V1 仅旧单设备 Key；V2 仅成员级 Hash；两种 DUAL 同时读写两份并指定权威版本。 */
public enum PresenceWriteMode {
  /** 仅写旧版单设备 Key，保持迁移前行为。 */
  V1,
  /** 双写两份，以 V1 为权威；V2 作为镜像并由续期补写。 */
  DUAL_V1,
  /** 双写两份，以 V2 为权威；续期可重建缺失的 V1 以支持回滚。 */
  DUAL_V2,
  /** 仅写 V2 成员级 Hash。 */
  V2
}
