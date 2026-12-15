package com.nightim.core.tenant.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("tenant")
public class Tenant {

  @TableId(type = IdType.AUTO)
  private Long id;

  private String tenantCode;
  private String name;
  private String status;
  private LocalDateTime createdAt;
  private LocalDateTime updatedAt;

  /** 获取租户 ID。 */
  public Long getId() {
    return id;
  }

  /** 设置租户 ID。 */
  public void setId(Long id) {
    this.id = id;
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
  public String getName() {
    return name;
  }

  /** 设置租户名称。 */
  public void setName(String name) {
    this.name = name;
  }

  /** 获取租户状态。 */
  public String getStatus() {
    return status;
  }

  /** 设置租户状态。 */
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
