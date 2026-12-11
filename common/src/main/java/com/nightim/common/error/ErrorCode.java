package com.nightim.common.error;

/** 统一错误码契约。业务模块各自实现枚举，公共错误码见 {@link CommonErrorCode}。 */
public interface ErrorCode {

  /** 获取数字错误码。 */
  int code();

  /** 获取错误信息。 */
  String message();

  /** 判断是否可重试，默认不可重试。 */
  default boolean retryable() {
    return false;
  }
}
