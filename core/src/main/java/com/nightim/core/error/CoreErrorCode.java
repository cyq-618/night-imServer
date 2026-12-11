package com.nightim.core.error;

import com.nightim.common.error.ErrorCode;

/** Core 领域错误码。编码前三位与 HTTP 状态一致；不与 WebSocket 协议错误码表重复。 */
public enum CoreErrorCode implements ErrorCode {
  TENANT_NOT_FOUND(40402, "租户不存在"),
  USER_NOT_FOUND(40403, "用户不存在"),
  MEMBER_NOT_FOUND(40404, "租户成员不存在"),
  DEPARTMENT_NOT_FOUND(40405, "部门不存在"),
  GROUP_NOT_FOUND(40406, "群组不存在"),
  CONVERSATION_NOT_FOUND(40407, "会话不存在"),
  GROUP_MEMBER_NOT_FOUND(40408, "群成员不存在"),
  MEMBER_STATUS_CONFLICT(40902, "成员状态不允许该操作"),
  GROUP_MEMBER_LIMIT_EXCEEDED(40903, "群成员数量超过上限"),
  GROUP_OWNER_RESTRICTED(40904, "群主身份不允许该操作");

  private final int code;
  private final String message;

  /** 创建错误码枚举项。 */
  CoreErrorCode(int code, String message) {
    this.code = code;
    this.message = message;
  }

  /** 返回错误码数值。 */
  @Override
  public int code() {
    return code;
  }

  /** 返回错误提示信息。 */
  @Override
  public String message() {
    return message;
  }
}
