package com.nightim.gateway.web.dto;

import com.nightim.gateway.auth.AuthContext;
import java.util.List;

public record MeView(
    /** 用户 ID。 */
    long userId,
    /** 租户 ID。 */
    long tenantId,
    /** 成员 ID。 */
    long memberId,
    /** 设备 ID。 */
    String deviceId,
    /** 角色列表。 */
    List<String> roles) {

  /** 由认证上下文转换当前身份视图。 */
  public static MeView from(AuthContext context) {
    return new MeView(
        context.userId(),
        context.tenantId(),
        context.memberId(),
        context.deviceId(),
        context.roles());
  }
}
