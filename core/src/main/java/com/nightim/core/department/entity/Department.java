package com.nightim.core.department.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("department")
public class Department {

  @TableId(type = IdType.AUTO)
  private Long id;

  private Long tenantId;
  private Long parentId;
  private String name;
  private Integer sortOrder;
  private String status;
  private LocalDateTime createdAt;
  private LocalDateTime updatedAt;

  /** 获取部门 ID。 */
  public Long getId() {
    return id;
  }

  /** 设置部门 ID。 */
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

  /** 获取父部门 ID。 */
  public Long getParentId() {
    return parentId;
  }

  /** 设置父部门 ID。 */
  public void setParentId(Long parentId) {
    this.parentId = parentId;
  }

  /** 获取部门名称。 */
  public String getName() {
    return name;
  }

  /** 设置部门名称。 */
  public void setName(String name) {
    this.name = name;
  }

  /** 获取同级排序值。 */
  public Integer getSortOrder() {
    return sortOrder;
  }

  /** 设置同级排序值。 */
  public void setSortOrder(Integer sortOrder) {
    this.sortOrder = sortOrder;
  }

  /** 获取部门状态。 */
  public String getStatus() {
    return status;
  }

  /** 设置部门状态。 */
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
