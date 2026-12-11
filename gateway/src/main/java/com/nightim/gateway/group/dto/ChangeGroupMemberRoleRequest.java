package com.nightim.gateway.group.dto;

import jakarta.validation.constraints.NotBlank;

public record ChangeGroupMemberRoleRequest(
    /** 目标角色。 */
    @NotBlank String role) {}
