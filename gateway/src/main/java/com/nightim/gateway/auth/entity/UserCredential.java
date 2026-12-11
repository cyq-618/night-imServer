package com.nightim.gateway.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("user_credential")
public class UserCredential {

  @TableId(type = IdType.INPUT)
  private Long userId;

  private String passwordHash;
  private String algorithm;

  /** 获取用户 ID。 */
  public Long getUserId() {
    return userId;
  }

  /** 设置用户 ID。 */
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

  /** 获取哈希算法。 */
  public String getAlgorithm() {
    return algorithm;
  }

  /** 设置哈希算法。 */
  public void setAlgorithm(String algorithm) {
    this.algorithm = algorithm;
  }
}
