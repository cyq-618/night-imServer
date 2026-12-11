package com.nightim.gateway.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("user_session")
public class UserSession {

  @TableId(type = IdType.AUTO)
  private Long id;

  private Long userId;
  private Long tenantId;
  private Long tenantMemberId;
  private String deviceId;
  private String refreshTokenHash;
  private String familyId;
  private LocalDateTime expiresAt;
  private LocalDateTime revokedAt;
  private LocalDateTime createdAt;

  /** 获取会话 ID。 */
  public Long getId() {
    return id;
  }

  /** 设置会话 ID。 */
  public void setId(Long id) {
    this.id = id;
  }

  /** 获取用户 ID。 */
  public Long getUserId() {
    return userId;
  }

  /** 设置用户 ID。 */
  public void setUserId(Long userId) {
    this.userId = userId;
  }

  /** 获取租户 ID。 */
  public Long getTenantId() {
    return tenantId;
  }

  /** 设置租户 ID。 */
  public void setTenantId(Long tenantId) {
    this.tenantId = tenantId;
  }

  /** 获取租户成员 ID。 */
  public Long getTenantMemberId() {
    return tenantMemberId;
  }

  /** 设置租户成员 ID。 */
  public void setTenantMemberId(Long tenantMemberId) {
    this.tenantMemberId = tenantMemberId;
  }

  /** 获取设备 ID。 */
  public String getDeviceId() {
    return deviceId;
  }

  /** 设置设备 ID。 */
  public void setDeviceId(String deviceId) {
    this.deviceId = deviceId;
  }

  /** 获取刷新令牌哈希。 */
  public String getRefreshTokenHash() {
    return refreshTokenHash;
  }

  /** 设置刷新令牌哈希。 */
  public void setRefreshTokenHash(String refreshTokenHash) {
    this.refreshTokenHash = refreshTokenHash;
  }

  /** 获取令牌家族 ID。 */
  public String getFamilyId() {
    return familyId;
  }

  /** 设置令牌家族 ID。 */
  public void setFamilyId(String familyId) {
    this.familyId = familyId;
  }

  /** 获取过期时间。 */
  public LocalDateTime getExpiresAt() {
    return expiresAt;
  }

  /** 设置过期时间。 */
  public void setExpiresAt(LocalDateTime expiresAt) {
    this.expiresAt = expiresAt;
  }

  /** 获取撤销时间。 */
  public LocalDateTime getRevokedAt() {
    return revokedAt;
  }

  /** 设置撤销时间。 */
  public void setRevokedAt(LocalDateTime revokedAt) {
    this.revokedAt = revokedAt;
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
