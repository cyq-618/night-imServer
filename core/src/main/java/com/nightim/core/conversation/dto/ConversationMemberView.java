package com.nightim.core.conversation.dto;

import java.time.LocalDateTime;

public record ConversationMemberView(
    /** 成员 ID。 */
    long memberId,
    /** 显示名称。 */
    String displayName,
    /** 头像地址。 */
    String avatarUrl,
    /** 成员编号。 */
    String memberNo,
    /** 加入会话时间。 */
    LocalDateTime joinedAt) {}
