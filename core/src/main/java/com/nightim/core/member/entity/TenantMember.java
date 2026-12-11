package com.nightim.core.member.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("tenant_member")
public class TenantMember {

  @TableId(type = IdType.AUTO)
  private Long id;

  private Long tenantId;
  private Long userId;
  private String memberNo;
  private String displayName;
  private String avatarUrl;
  private String status;
  private LocalDateTime joinedAt;
  private LocalDateTime createdAt;
  private LocalDateTime updatedAt;

  /** 获取成员 ID。 */
  public Long getId() {
    return id;
  }

  /** 设置成员 ID。 */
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

  /** 获取全局账号 ID。 */
  public Long getUserId() {
    return userId;
  }

  /** 设置全局账号 ID。 */
  public void setUserId(Long userId) {
    this.userId = userId;
  }

  /** 获取成员编号。 */
  public String getMemberNo() {
    return memberNo;
  }

  /** 设置成员编号。 */
  public void setMemberNo(String memberNo) {
    this.memberNo = memberNo;
  }

  /** 获取显示名称。 */
  public String getDisplayName() {
    return displayName;
  }

  /** 设置显示名称。 */
  public void setDisplayName(String displayName) {
    this.displayName = displayName;
  }

  /** 获取头像地址。 */
  public String getAvatarUrl() {
    return avatarUrl;
  }

  /** 设置头像地址。 */
  public void setAvatarUrl(String avatarUrl) {
    this.avatarUrl = avatarUrl;
  }

  /** 获取成员状态。 */
  public String getStatus() {
    return status;
  }

  /** 设置成员状态。 */
  public void setStatus(String status) {
    this.status = status;
  }

  /** 获取加入租户时间。 */
  public LocalDateTime getJoinedAt() {
    return joinedAt;
  }

  /** 设置加入租户时间。 */
  public void setJoinedAt(LocalDateTime joinedAt) {
    this.joinedAt = joinedAt;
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
