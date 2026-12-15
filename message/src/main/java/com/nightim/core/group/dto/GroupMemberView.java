package com.nightim.core.group.dto;

import java.time.LocalDateTime;

public record GroupMemberView(
    /** 成员 ID。 */
    long memberId,
    /** 显示名称。 */
    String displayName,
    /** 头像地址。 */
    String avatarUrl,
    /** 成员编号。 */
    String memberNo,
    /** 群内角色。 */
    String role,
    /** 加入群时间。 */
    LocalDateTime joinedAt) {}
