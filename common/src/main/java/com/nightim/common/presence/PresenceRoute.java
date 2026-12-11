package com.nightim.common.presence;

/** 设备当前在线路由快照。expireAt 只是观测信息，真正的过期由 Redis Key TTL 兜底。 */
public record PresenceRoute(
    /** 租户 ID。 */
    long tenantId,
    /** 成员 ID。 */
    long memberId,
    /** 设备 ID。 */
    String deviceId,
    /** 所在节点 ID。 */
    String nodeId,
    /** 连接 ID。 */
    String connectionId,
    /** 过期时间戳。 */
    long expireAt) {}
