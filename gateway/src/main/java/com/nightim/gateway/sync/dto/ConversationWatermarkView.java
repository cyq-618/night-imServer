package com.nightim.gateway.sync.dto;

/** 会话同步水位（来自 Message 权威写入视图），客户端与本地设备游标比较后决定补拉。 */
public record ConversationWatermarkView(
    /** 会话 ID。 */
    long conversationId,
    /** 会话类型。 */
    String conversationType,
    /** 会话最新序号。 */
    long lastSeq) {}
