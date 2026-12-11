package com.nightim.common.error;

/** 跨模块使用的公共错误码。编码区间与 WebSocket 协议文档保持一致。 */
public enum CommonErrorCode implements ErrorCode {
  INVALID_ARGUMENT(40001, "参数非法"),
  PAYLOAD_TOO_LARGE(40002, "请求内容超过上限"),
  UNAUTHENTICATED(40101, "未认证"),
  TOKEN_EXPIRED(40102, "凭证已过期"),
  INVALID_TOKEN(40103, "凭证无效"),
  FORBIDDEN(40301, "无权限"),
  RATE_LIMITED(42901, "请求过于频繁", true),
  INTERNAL_ERROR(50001, "服务内部错误", true),
  SERVICE_UNAVAILABLE(50301, "服务暂不可用", true);

  private final int code;
  private final String message;
  private final boolean retryable;

  /** 创建不可重试错误码。 */
  CommonErrorCode(int code, String message) {
    this(code, message, false);
  }

  /** 创建错误码并指定是否可重试。 */
  CommonErrorCode(int code, String message, boolean retryable) {
    this.code = code;
    this.message = message;
    this.retryable = retryable;
  }

  /** 获取错误码。 */
  @Override
  public int code() {
    return code;
  }

  /** 获取错误信息。 */
  @Override
  public String message() {
    return message;
  }

  /** 判断是否可重试。 */
  @Override
  public boolean retryable() {
    return retryable;
  }
}
