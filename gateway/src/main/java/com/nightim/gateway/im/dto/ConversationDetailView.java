package com.nightim.gateway.im.dto;

import java.time.LocalDateTime;
import java.util.List;

public record ConversationDetailView(
    /** 会话 ID。 */
    long conversationId,
    /** 会话类型。 */
    String conversationType,
    /** 关联群 ID。 */
    Long groupId,
    /** 会话标题。 */
    String title,
    /** 单聊对端成员 ID。 */
    Long peerMemberId,
    /** 成员数。 */
    int memberCount,
    /** 最新序号。 */
    long lastSeq,
    /** 创建时间。 */
    LocalDateTime createdAt,
    /** 会话成员列表。 */
    List<ConversationMemberView> members) {}
