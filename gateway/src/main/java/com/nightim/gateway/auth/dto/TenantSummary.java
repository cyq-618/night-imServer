package com.nightim.gateway.auth.dto;

import com.nightim.gateway.auth.CoreIdentityClient.MembershipDto;
import java.util.List;

public record TenantSummary(
    /** 租户 ID。 */
    long tenantId,
    /** 租户编码。 */
    String tenantCode,
    /** 租户名称。 */
    String tenantName,
    /** 成员 ID。 */
    long memberId,
    /** 显示名。 */
    String displayName,
    /** 角色列表。 */
    List<String> roles) {

  /** 由成员关系转换租户摘要。 */
  public static TenantSummary from(MembershipDto membership) {
    return new TenantSummary(
        membership.tenantId(),
        membership.tenantCode(),
        membership.tenantName(),
        membership.memberId(),
        membership.displayName(),
        membership.roles());
  }
}
