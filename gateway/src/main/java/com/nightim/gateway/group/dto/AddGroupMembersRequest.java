package com.nightim.gateway.group.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

public record AddGroupMembersRequest(
    /** 待添加成员 ID 列表。 */
    @NotEmpty @Size(max = 1000) List<Long> memberIds) {}
