package com.nightim.gateway.auth;

import com.nightim.common.error.ErrorCode;

/** 认证域错误码。40101-40106、40301-40303 已被 WebSocket 协议表使用，这里只占未用区间。 */
public enum AuthErrorCode implements ErrorCode {
  INVALID_CREDENTIALS(40107, "账号或密码错误"),
  SELECTION_TOKEN_INVALID(40108, "租户选择凭证无效或已过期"),
  REFRESH_TOKEN_INVALID(40109, "刷新令牌无效或已过期"),
  REFRESH_TOKEN_REUSED(40110, "刷新令牌已失效，请重新登录"),
  ACCOUNT_DISABLED(40304, "账号已禁用"),
  NO_TENANT_MEMBERSHIP(40305, "账号没有可用的租户"),
  TENANT_NOT_ACCESSIBLE(40306, "无权进入该租户");

  private final int code;
  private final String message;

  /** 创建认证错误码。 */
  AuthErrorCode(int code, String message) {
    this.code = code;
    this.message = message;
  }

  /** 返回错误码数值。 */
  @Override
  public int code() {
    return code;
  }

  /** 返回错误提示文案。 */
  @Override
  public String message() {
    return message;
  }
}
