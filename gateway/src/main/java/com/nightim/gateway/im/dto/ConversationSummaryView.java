package com.nightim.gateway.im.dto;

import java.time.LocalDateTime;

public record ConversationSummaryView(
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
    /** 对端头像地址。 */
    String peerAvatarUrl,
    /** 成员数。 */
    int memberCount,
    /** 最新序号。 */
    long lastSeq,
    /** 创建时间。 */
    LocalDateTime createdAt,
    /** 更新时间。 */
    LocalDateTime updatedAt,
    /** 未读数量（水位近似值）。 */
    long unreadCount,
    /** 是否存在未读红点。 */
    boolean hasUnread) {

  /** 合并 Message 返回的未读信息，保持其他字段不变。 */
  public ConversationSummaryView withUnread(long unreadCount, boolean hasUnread) {
    return new ConversationSummaryView(
        conversationId,
        conversationType,
        groupId,
        title,
        peerMemberId,
        peerAvatarUrl,
        memberCount,
        lastSeq,
        createdAt,
        updatedAt,
        unreadCount,
        hasUnread);
  }
}
