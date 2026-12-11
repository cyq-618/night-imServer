package com.nightim.common.cache;

/**
 * 群成员热点缓存 Key。Message 回源重建、Core 群成员变更后失效共用同一格式， 避免两个服务各自拼 Key 导致失效不到。
 *
 * <p>值格式：按 member_id 升序的逗号分隔成员 ID，包含发送者；发送者在展开时过滤。 Key 带 v1，后续值格式变化时可以直接换版本而不是兼容旧值。
 */
public final class GroupMemberCacheKey {

  private static final String PREFIX = "nightim:cache:group-members:v1:";

  /** 创建 Key 工具。 */
  private GroupMemberCacheKey() {}

  /** 按租户与会话拼出群成员缓存 Key。 */
  public static String of(long tenantId, long conversationId) {
    return PREFIX + tenantId + ':' + conversationId;
  }
}
