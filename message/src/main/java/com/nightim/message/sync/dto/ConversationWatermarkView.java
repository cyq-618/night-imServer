package com.nightim.message.sync.dto;

/** 会话同步水位。lastSeq 来自 im_conversation 权威写入视图，客户端拿它和自己的 设备游标比较，决定哪些会话需要增量同步。 */
public record ConversationWatermarkView(
    /** 会话 ID。 */
    long conversationId,
    /** 会话类型。 */
    String conversationType,
    /** 会话最新 seq。 */
    long lastSeq) {}
