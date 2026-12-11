package com.nightim.gateway.directory.dto;

import java.util.List;

public record DirectoryMemberView(
    /** 成员 ID。 */
    long memberId,
    /** 显示名。 */
    String displayName,
    /** 头像地址。 */
    String avatarUrl,
    /** 成员编号。 */
    String memberNo,
    /** 所属部门列表。 */
    List<DepartmentRef> departments) {}
