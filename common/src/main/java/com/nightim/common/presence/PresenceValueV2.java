package com.nightim.common.presence;

/**
 * 成员级 Presence Hash（V2）中单台设备的在线路由值。
 *
 * <p>线上格式为固定字段的 UTF-8 JSON：node_id、connection_id 为非空字符串，expire_at 为 Unix 毫秒时间戳（Java long）。 编码与解码统一走
 * {@link PresenceCodecV2}，读侧必须按 expire_at 过滤过期项。
 */
public record PresenceValueV2(
    /** 所在 Connect 节点 ID，非空。 */
    String nodeId,
    /** 当前持有路由的连接 ID，非空。 */
    String connectionId,
    /** 设备逻辑过期时间（Unix 毫秒）。 */
    long expireAt) {}
