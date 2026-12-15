package com.nightim.core.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("user_account")
public class UserAccount {

  @TableId(type = IdType.AUTO)
  private Long id;

  private String username;
  private String displayName;
  private String avatarUrl;
  private String status;
  private LocalDateTime createdAt;
  private LocalDateTime updatedAt;

  /** 获取账号 ID。 */
  public Long getId() {
    return id;
  }

  /** 设置账号 ID。 */
  public void setId(Long id) {
    this.id = id;
  }

  /** 获取登录用户名。 */
  public String getUsername() {
    return username;
  }

  /** 设置登录用户名。 */
  public void setUsername(String username) {
    this.username = username;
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

  /** 获取账号状态。 */
  public String getStatus() {
    return status;
  }

  /** 设置账号状态。 */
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
