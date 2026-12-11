package com.nightim.core.group.dto;

import java.util.List;

public record AddGroupMembersRequest(
    /** 待添加的成员 ID 列表。 */
    List<Long> memberIds) {}
