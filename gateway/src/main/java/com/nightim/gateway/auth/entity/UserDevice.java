package com.nightim.gateway.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("user_device")
public class UserDevice {

  @TableId(type = IdType.AUTO)
  private Long id;

  private Long userId;
  private String deviceId;
  private String platform;
  private String deviceName;
  private LocalDateTime lastActiveAt;

  /** 获取设备记录 ID。 */
  public Long getId() {
    return id;
  }

  /** 设置设备记录 ID。 */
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

  /** 获取设备 ID。 */
  public String getDeviceId() {
    return deviceId;
  }

  /** 设置设备 ID。 */
  public void setDeviceId(String deviceId) {
    this.deviceId = deviceId;
  }

  /** 获取设备平台。 */
  public String getPlatform() {
    return platform;
  }

  /** 设置设备平台。 */
  public void setPlatform(String platform) {
    this.platform = platform;
  }

  /** 获取设备名称。 */
  public String getDeviceName() {
    return deviceName;
  }

  /** 设置设备名称。 */
  public void setDeviceName(String deviceName) {
    this.deviceName = deviceName;
  }

  /** 获取最后活跃时间。 */
  public LocalDateTime getLastActiveAt() {
    return lastActiveAt;
  }

  /** 设置最后活跃时间。 */
  public void setLastActiveAt(LocalDateTime lastActiveAt) {
    this.lastActiveAt = lastActiveAt;
  }
}
