package com.nightim.connect.presence;

/** Presence Lua 脚本返回码的固定映射；每个枚举对应一个有界指标标签值。 */
public enum PresenceWriteResult {
  /** 权威路径写入成功。 */
  APPLIED(0, "applied"),
  /** 事件在队列中滞留超过 TTL，拒绝执行。 */
  STALE_TASK(1, "stale_task"),
  /** V2 成员 Hash 达到物理保护上限，新设备被拒绝。 */
  AT_CAPACITY(2, "at_capacity"),
  /** 目标设备 Field 不存在。 */
  MISSING(3, "missing"),
  /** 目标值无法解析或字段不完整。 */
  CORRUPT(4, "corrupt"),
  /** connection_id / node_id 与当前持有者不符。 */
  OWNER_MISMATCH(5, "owner_mismatch"),
  /** 旧值已过期，拒绝续期。 */
  EXPIRED(6, "expired"),
  /** 新过期时间不晚于旧值，拒绝写入。 */
  NOT_NEWER(7, "not_newer"),
  /** Key 类型不是 Hash。 */
  WRONG_TYPE(8, "wrong_type"),
  /** 权威路径已写入，镜像路径失败（容量、类型或持有者冲突）。 */
  MIRROR_FAILED(9, "mirror_failed"),
  /** 权威路径已写入，镜像缺失的 Field 已补写。 */
  BACKFILLED(10, "backfilled"),
  /** 脚本入参非法。 */
  INVALID_ARGUMENT(11, "invalid_argument");

  private final long code;
  private final String tag;

  PresenceWriteResult(long code, String tag) {
    this.code = code;
    this.tag = tag;
  }

  /** 返回 Lua 脚本整数返回码。 */
  public long code() {
    return code;
  }

  /** 返回指标标签值。 */
  public String tag() {
    return tag;
  }

  /** 按脚本返回码映射枚举；未知返回码抛 IllegalArgumentException 由调用方按异常计数。 */
  public static PresenceWriteResult fromCode(long code) {
    for (PresenceWriteResult result : values()) {
      if (result.code == code) {
        return result;
      }
    }
    throw new IllegalArgumentException("Unknown presence script result code: " + code);
  }
}
