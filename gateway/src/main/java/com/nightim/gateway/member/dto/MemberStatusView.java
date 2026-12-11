package com.nightim.gateway.member.dto;

public record MemberStatusView(
    /** 成员 ID。 */
    long memberId,
    /** 变更后状态。 */
    String status) {}
