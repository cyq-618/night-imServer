package com.nightim.core.member.mapper.row;

public class MembershipRow {

  private Long memberId;
  private Long tenantId;
  private String tenantCode;
  private String tenantName;
  private String displayName;
  private String status;

  /** 获取成员 ID。 */
  public Long getMemberId() {
    return memberId;
  }

  /** 设置成员 ID。 */
  public void setMemberId(Long memberId) {
    this.memberId = memberId;
  }

  /** 获取租户 ID。 */
  public Long getTenantId() {
    return tenantId;
  }

  /** 设置租户 ID。 */
  public void setTenantId(Long tenantId) {
    this.tenantId = tenantId;
  }

  /** 获取租户编码。 */
  public String getTenantCode() {
    return tenantCode;
  }

  /** 设置租户编码。 */
  public void setTenantCode(String tenantCode) {
    this.tenantCode = tenantCode;
  }

  /** 获取租户名称。 */
  public String getTenantName() {
    return tenantName;
  }

  /** 设置租户名称。 */
  public void setTenantName(String tenantName) {
    this.tenantName = tenantName;
  }

  /** 获取显示名称。 */
  public String getDisplayName() {
    return displayName;
  }

  /** 设置显示名称。 */
  public void setDisplayName(String displayName) {
    this.displayName = displayName;
  }

  /** 获取成员状态。 */
  public String getStatus() {
    return status;
  }

  /** 设置成员状态。 */
  public void setStatus(String status) {
    this.status = status;
  }
}
