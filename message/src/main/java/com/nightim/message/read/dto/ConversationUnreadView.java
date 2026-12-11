package com.nightim.message.read.dto;

/** 会话未读视图：未读数是水位近似值，允许 seq 跳号导致少量偏差。 */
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
