package com.nightim.core.member.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("tenant_member_role")
public class TenantMemberRole {

  @TableId(type = IdType.AUTO)
  private Long id;

  private Long tenantId;
  private Long memberId;
  private String roleCode;
  private LocalDateTime createdAt;

  /** 获取主键。 */
  public Long getId() {
    return id;
  }

  /** 设置主键。 */
  public void setId(Long id) {
    this.id = id;
  }

  /** 获取租户 ID。 */
  public Long getTenantId() {
    return tenantId;
  }

  /** 设置租户 ID。 */
  public void setTenantId(Long tenantId) {
    this.tenantId = tenantId;
  }

  /** 获取成员 ID。 */
  public Long getMemberId() {
    return memberId;
  }

  /** 设置成员 ID。 */
  public void setMemberId(Long memberId) {
    this.memberId = memberId;
  }

  /** 获取角色编码。 */
  public String getRoleCode() {
    return roleCode;
  }

  /** 设置角色编码。 */
  public void setRoleCode(String roleCode) {
    this.roleCode = roleCode;
  }

  /** 获取创建时间。 */
  public LocalDateTime getCreatedAt() {
    return createdAt;
  }

  /** 设置创建时间。 */
  public void setCreatedAt(LocalDateTime createdAt) {
    this.createdAt = createdAt;
  }
}
