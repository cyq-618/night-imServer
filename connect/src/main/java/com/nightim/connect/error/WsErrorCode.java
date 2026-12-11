package com.nightim.connect.error;

import com.nightim.common.error.ErrorCode;

/** WebSocket 协议层错误码，与 docs/api/websocket-protocol.md §8 保持一致。 */
public enum WsErrorCode implements ErrorCode {
  UNSUPPORTED_PROTOCOL_VERSION(40003, "协议版本不支持"),
  UNSUPPORTED_COMMAND(40004, "未知命令"),
  MALFORMED_FRAME(40005, "帧内容无法解析"),
  AUTH_TIMEOUT(40104, "首帧鉴权超时"),
  AUTH_ATTEMPTS_EXCEEDED(40105, "鉴权失败次数超限"),
  ALREADY_AUTHENTICATED(40106, "已完成鉴权"),
  SERVER_SHUTTING_DOWN(50302, "服务停机", true);

  private final int code;
  private final String message;
  private final boolean retryable;

  /** 创建不可重试的错误码。 */
  WsErrorCode(int code, String message) {
    this(code, message, false);
  }

  /** 创建错误码并指定是否可重试。 */
  WsErrorCode(int code, String message, boolean retryable) {
    this.code = code;
    this.message = message;
    this.retryable = retryable;
  }

  /** 返回数字错误码。 */
  @Override
  public int code() {
    return code;
  }

  /** 返回默认错误信息。 */
  @Override
  public String message() {
    return message;
  }

  /** 返回客户端是否可重试。 */
  @Override
  public boolean retryable() {
    return retryable;
  }
}
