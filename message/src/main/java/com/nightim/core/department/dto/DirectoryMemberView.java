package com.nightim.core.department.dto;

import java.util.List;

/** 通讯录成员视图。仅暴露组织展示所需字段，不含账号、凭证或联系方式。 */
public record DirectoryMemberView(
    /** 成员 ID。 */
    long memberId,
    /** 显示名称。 */
    String displayName,
    /** 头像地址。 */
    String avatarUrl,
    /** 成员编号。 */
    String memberNo,
    /** 所属部门列表。 */
    List<DepartmentRef> departments) {}
