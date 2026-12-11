package com.nightim.core.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("user_credential")
public class UserCredential {

  @TableId(type = IdType.INPUT)
  private Long userId;

  private String passwordHash;
  private String algorithm;
  private LocalDateTime updatedAt;

  /** 获取账号 ID。 */
  public Long getUserId() {
    return userId;
  }

  /** 设置账号 ID。 */
  public void setUserId(Long userId) {
    this.userId = userId;
  }

  /** 获取密码哈希。 */
  public String getPasswordHash() {
    return passwordHash;
  }

  /** 设置密码哈希。 */
  public void setPasswordHash(String passwordHash) {
    this.passwordHash = passwordHash;
  }

  /** 获取哈希算法标识。 */
  public String getAlgorithm() {
    return algorithm;
  }

  /** 设置哈希算法标识。 */
  public void setAlgorithm(String algorithm) {
    this.algorithm = algorithm;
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
