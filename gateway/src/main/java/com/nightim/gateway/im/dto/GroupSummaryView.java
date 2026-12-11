package com.nightim.gateway.im.dto;

import java.time.LocalDateTime;

public record GroupSummaryView(
    /** 群 ID。 */
    long groupId,
    /** 群名称。 */
    String name,
    /** 群主成员 ID。 */
    long ownerMemberId,
    /** 当前成员角色。 */
    String myRole,
    /** 关联会话 ID。 */
    long conversationId,
    /** 成员数。 */
    int memberCount,
    /** 创建时间。 */
    LocalDateTime createdAt) {}
