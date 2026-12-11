package com.nightim.core.member.dto;

/** 成员状态变更结果。userId 供 Gateway 撤销该成员在该租户下的刷新会话。 */
public record MemberStatusView(
    /** 成员 ID。 */
    long memberId,
    /** 全局账号 ID。 */
    long userId,
    /** 变更前状态。 */
    String previousStatus,
    /** 变更后状态。 */
    String status) {}
