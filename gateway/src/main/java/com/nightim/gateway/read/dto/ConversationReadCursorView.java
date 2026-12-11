package com.nightim.gateway.read.dto;

/** 会话已读水位结果，用于"整个会话标记已读"。 */
public record ConversationReadCursorView(
    /** 会话 ID。 */
    long conversationId,
    /** 推进后的已读水位。 */
    long lastReadSeq) {}
