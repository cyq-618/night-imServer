package com.nightim.gateway.group.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

public record CreateGroupRequest(
    /** 群名称。 */
    @NotBlank @Size(max = 128) String name,
    /** 初始成员 ID 列表。 */
    @Size(max = 1000) List<Long> memberIds) {}
