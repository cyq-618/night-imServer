package com.nightim.core.group.dto;

import java.util.List;

public record CreateGroupRequest(
    /** 群名称。 */
    String name,
    /** 初始成员 ID 列表。 */
    List<Long> memberIds) {}
