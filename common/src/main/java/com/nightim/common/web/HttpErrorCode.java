package com.nightim.common.web;

import com.nightim.common.error.ErrorCode;

/**
 * HTTP 传输层专用错误码。不进入 WebSocket 协议错误码表（见 docs/api/websocket-protocol.md）， 避免与 40401
 * CONVERSATION_NOT_FOUND 等业务错误语义冲突。
 */
enum HttpErrorCode implements ErrorCode {
  NOT_FOUND(40400, "资源不存在"),
  METHOD_NOT_ALLOWED(40500, "请求方法不支持");

  private final int code;
  private final String message;

  /** 创建 HTTP 传输层错误码。 */
  HttpErrorCode(int code, String message) {
    this.code = code;
    this.message = message;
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
}
