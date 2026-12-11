package com.nightim.core.group.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("im_group")
public class ImGroup {

  @TableId(type = IdType.AUTO)
  private Long id;

  private Long tenantId;
  private String name;
  private Long ownerMemberId;
  private String status;
  private LocalDateTime createdAt;
  private LocalDateTime updatedAt;

  /** 获取群 ID。 */
  public Long getId() {
    return id;
  }

  /** 设置群 ID。 */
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

  /** 获取群名称。 */
  public String getName() {
    return name;
  }

  /** 设置群名称。 */
  public void setName(String name) {
    this.name = name;
  }

  /** 获取群主成员 ID。 */
  public Long getOwnerMemberId() {
    return ownerMemberId;
  }

  /** 设置群主成员 ID。 */
  public void setOwnerMemberId(Long ownerMemberId) {
    this.ownerMemberId = ownerMemberId;
  }

  /** 获取群状态。 */
  public String getStatus() {
    return status;
  }

  /** 设置群状态。 */
  public void setStatus(String status) {
    this.status = status;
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
