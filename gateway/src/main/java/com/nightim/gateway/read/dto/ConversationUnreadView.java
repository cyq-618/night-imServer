package com.nightim.gateway.read.dto;

/** 会话未读视图，字段与 Message 内部接口保持一致。 */
public record ConversationUnreadView(
    /** 会话 ID。 */
    long conversationId,
    /** 会话最新 seq。 */
    long lastSeq,
    /** 成员已读水位。 */
    long lastReadSeq,
    /** 未读数量，最小为 0。 */
    long unreadCount,
    /** 是否存在未读。 */
    boolean hasUnread) {}
