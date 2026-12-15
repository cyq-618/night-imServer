package com.nightim.common.presence;

/** 设备当前在线路由快照。V1 的 expireAt 只是观测信息，过期由 Redis Key TTL 兜底；V2 读侧必须按 expireAt > nowMs 过滤。 */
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
