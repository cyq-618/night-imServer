package com.nightim.common.error;

import java.util.Objects;

/** 可预期的业务异常。由 Web 层的统一异常处理转换为 {@code ApiResponse}，不要在各处 try/catch。 */
public class BusinessException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final ErrorCode errorCode;

  /** 按错误码创建异常，消息取错误码默认信息。 */
  public BusinessException(ErrorCode errorCode) {
    this(
        errorCode, Objects.requireNonNull(errorCode, "errorCode must not be null").message(), null);
  }

  /** 按错误码与自定义消息创建异常。 */
  public BusinessException(ErrorCode errorCode, String message) {
    this(errorCode, message, null);
  }

  /** 按错误码、消息与原因创建异常。 */
  public BusinessException(ErrorCode errorCode, String message, Throwable cause) {
    super(message, cause);
    this.errorCode = Objects.requireNonNull(errorCode, "errorCode must not be null");
  }

  /** 获取错误码。 */
  public ErrorCode errorCode() {
    return errorCode;
  }

  /** 判断该异常是否可重试。 */
  public boolean retryable() {
    return errorCode.retryable();
  }
}
