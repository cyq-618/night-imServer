package com.nightim.core.member.dto;

public record ChangeMemberStatusRequest(
    /** 目标状态。 */
    String status) {}
