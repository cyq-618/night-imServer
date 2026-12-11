package com.nightim.core.group.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("im_group_member")
public class ImGroupMember {

  @TableId(type = IdType.AUTO)
  private Long id;

  private Long tenantId;
  private Long groupId;
  private Long memberId;
  private String roleCode;
  private String status;
  private LocalDateTime joinedAt;
  private LocalDateTime leftAt;
  private LocalDateTime createdAt;
  private LocalDateTime updatedAt;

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

  /** 获取群 ID。 */
  public Long getGroupId() {
    return groupId;
  }

  /** 设置群 ID。 */
  public void setGroupId(Long groupId) {
    this.groupId = groupId;
  }

  /** 获取成员 ID。 */
  public Long getMemberId() {
    return memberId;
  }

  /** 设置成员 ID。 */
  public void setMemberId(Long memberId) {
    this.memberId = memberId;
  }

  /** 获取群内角色编码。 */
  public String getRoleCode() {
    return roleCode;
  }

  /** 设置群内角色编码。 */
  public void setRoleCode(String roleCode) {
    this.roleCode = roleCode;
  }

  /** 获取成员状态。 */
  public String getStatus() {
    return status;
  }

  /** 设置成员状态。 */
  public void setStatus(String status) {
    this.status = status;
  }

  /** 获取加入群时间。 */
  public LocalDateTime getJoinedAt() {
    return joinedAt;
  }

  /** 设置加入群时间。 */
  public void setJoinedAt(LocalDateTime joinedAt) {
    this.joinedAt = joinedAt;
  }

  /** 获取离群时间。 */
  public LocalDateTime getLeftAt() {
    return leftAt;
  }

  /** 设置离群时间。 */
  public void setLeftAt(LocalDateTime leftAt) {
    this.leftAt = leftAt;
  }

  /** 获取创建时间。 */
  public LocalDateTime getCreatedAt() {
    return createdAt;
  }

  /** 设置创建时间。 */
  public void setCreatedAt(LocalDateTime createdAt) {
    this.createdAt = createdAt;
  }

  /** 获取更新时间。 */
  public LocalDateTime getUpdatedAt() {
    return updatedAt;
  }

  /** 设置更新时间。 */
  public void setUpdatedAt(LocalDateTime updatedAt) {
    this.updatedAt = updatedAt;
  }
}
