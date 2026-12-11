package com.nightim.gateway.im.dto;

import java.time.LocalDateTime;

public record GroupMemberView(
    /** 成员 ID。 */
    long memberId,
    /** 显示名。 */
    String displayName,
    /** 头像地址。 */
    String avatarUrl,
    /** 成员编号。 */
    String memberNo,
    /** 群内角色。 */
    String role,
    /** 加入时间。 */
    LocalDateTime joinedAt) {}
