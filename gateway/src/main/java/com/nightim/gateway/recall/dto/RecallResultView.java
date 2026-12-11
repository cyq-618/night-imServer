package com.nightim.gateway.recall.dto;

/** 撤回结果。messageId 是消息 UUID；recalledAt 为 epoch millis。 */
public record RecallResultView(
    /** 消息 UUID。 */
    String messageId,
    /** 会话 ID。 */
    long conversationId,
    /** 撤回时间戳。 */
    long recalledAt) {}
