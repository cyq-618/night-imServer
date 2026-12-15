package com.nightim.core.conversation.dto;

import java.time.LocalDateTime;
import java.util.List;

public record ConversationDetailView(
    /** 会话 ID。 */
    long conversationId,
    /** 会话类型。 */
    String conversationType,
    /** 群 ID，单聊为空。 */
    Long groupId,
    /** 会话标题。 */
    String title,
    /** 单聊对端成员 ID，群聊为空。 */
    Long peerMemberId,
    /** 成员数量。 */
    int memberCount,
    /** 会话最新 seq。 */
    long lastSeq,
    /** 创建时间。 */
    LocalDateTime createdAt,
    /** 会话成员列表。 */
    List<ConversationMemberView> members) {}
