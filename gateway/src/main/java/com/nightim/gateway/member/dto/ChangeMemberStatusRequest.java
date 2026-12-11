package com.nightim.gateway.member.dto;

import jakarta.validation.constraints.NotBlank;

public record ChangeMemberStatusRequest(
    /** 目标成员状态。 */
    @NotBlank String status) {}
