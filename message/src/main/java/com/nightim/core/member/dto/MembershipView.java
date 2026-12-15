package com.nightim.core.member.dto;

import java.util.List;

/** 登录选择租户所需的成员归属视图。不含任何凭证信息。 */
public record MembershipView(
    /** 租户 ID。 */
    long tenantId,
    /** 租户编码。 */
    String tenantCode,
    /** 租户名称。 */
    String tenantName,
    /** 成员 ID。 */
    long memberId,
    /** 显示名称。 */
    String displayName,
    /** 成员状态。 */
    String status,
    /** 成员角色编码列表。 */
    List<String> roles) {}
