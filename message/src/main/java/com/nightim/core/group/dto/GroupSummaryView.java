package com.nightim.core.group.dto;

import java.time.LocalDateTime;

public record GroupSummaryView(
    /** 群 ID。 */
    long groupId,
    /** 群名称。 */
    String name,
    /** 群主成员 ID。 */
    long ownerMemberId,
    /** 当前查看者角色。 */
    String myRole,
    /** 群会话 ID。 */
    long conversationId,
    /** 成员数量。 */
    int memberCount,
    /** 创建时间。 */
    LocalDateTime createdAt) {}
