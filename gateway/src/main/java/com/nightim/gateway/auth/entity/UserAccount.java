package com.nightim.gateway.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("user_account")
public class UserAccount {

  @TableId(type = IdType.AUTO)
  private Long id;

  private String username;
  private String displayName;
  private String status;

  /** 获取账号 ID。 */
  public Long getId() {
    return id;
  }

  /** 设置账号 ID。 */
  public void setId(Long id) {
    this.id = id;
  }

  /** 获取用户名。 */
  public String getUsername() {
    return username;
  }

  /** 设置用户名。 */
  public void setUsername(String username) {
    this.username = username;
  }

  /** 获取显示名。 */
  public String getDisplayName() {
    return displayName;
  }

  /** 设置显示名。 */
  public void setDisplayName(String displayName) {
    this.displayName = displayName;
  }

  /** 获取账号状态。 */
  public String getStatus() {
    return status;
  }

  /** 设置账号状态。 */
  public void setStatus(String status) {
    this.status = status;
  }
}
