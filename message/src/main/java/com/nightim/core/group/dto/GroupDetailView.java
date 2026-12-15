package com.nightim.core.group.dto;

import java.time.LocalDateTime;
import java.util.List;

public record GroupDetailView(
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
    /** 创建时间。 */
    LocalDateTime createdAt,
    /** 群成员列表。 */
    List<GroupMemberView> members) {}
