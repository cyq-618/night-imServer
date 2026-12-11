package com.nightim.message.recall.dto;

/** 撤回结果。messageId 是消息 UUID，不是数据库自增主键； recalledAt 为 epoch millis，重复撤回返回首次撤回时间。 */
public record RecallResultView(
    /** 消息 UUID。 */
    String messageId,
    /** 会话 ID。 */
    long conversationId,
    /** 撤回时间（epoch millis）。 */
    long recalledAt) {}
