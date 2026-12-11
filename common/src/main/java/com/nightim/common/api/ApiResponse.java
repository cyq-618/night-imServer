package com.nightim.common.api;

import com.nightim.common.error.ErrorCode;
import java.util.Objects;

/** HTTP API 统一响应体。成功码固定为 0，业务错误码由 {@link ErrorCode} 提供。 */
public record ApiResponse<T>(
    /** 状态码。 */
    int code,
    /** 提示信息。 */
    String message,
    /** 响应数据。 */
    T data,
    /** 链路标识。 */
    String requestId) {

  public static final int SUCCESS_CODE = 0;

  /** 校验提示信息非空。 */
  public ApiResponse {
    Objects.requireNonNull(message, "message must not be null");
  }

  /** 构造成功响应。 */
  public static <T> ApiResponse<T> ok(T data) {
    return ok(data, null);
  }

  /** 构造带链路标识的成功响应。 */
  public static <T> ApiResponse<T> ok(T data, String requestId) {
    return new ApiResponse<>(SUCCESS_CODE, "OK", data, requestId);
  }

  /** 按错误码构造失败响应。 */
  public static <T> ApiResponse<T> failure(ErrorCode errorCode) {
    Objects.requireNonNull(errorCode, "errorCode must not be null");
    return failure(errorCode, errorCode.message(), null);
  }

  /** 按错误码与链路标识构造失败响应。 */
  public static <T> ApiResponse<T> failure(ErrorCode errorCode, String requestId) {
    Objects.requireNonNull(errorCode, "errorCode must not be null");
    return failure(errorCode, errorCode.message(), requestId);
  }

  /** 按错误码、提示信息与链路标识构造失败响应。 */
  public static <T> ApiResponse<T> failure(ErrorCode errorCode, String message, String requestId) {
    Objects.requireNonNull(errorCode, "errorCode must not be null");
    return new ApiResponse<>(errorCode.code(), message, null, requestId);
  }

  /** 判断响应是否成功。 */
  public boolean success() {
    return code == SUCCESS_CODE;
  }
}
