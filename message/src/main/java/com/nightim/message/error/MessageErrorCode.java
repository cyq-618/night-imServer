package com.nightim.message.error;

import com.nightim.common.error.ErrorCode;

/** Message 领域错误码。编码与 WebSocket 协议错误码表保持一致，避开 common / core 已占用区间。 */
public enum MessageErrorCode implements ErrorCode {
  NOT_CONVERSATION_MEMBER(40302, "不在会话成员范围"),
  ATTACHMENT_FORBIDDEN(40305, "无权访问该附件"),
  MESSAGE_RECALL_FORBIDDEN(40307, "无权撤回该消息"),
  CONVERSATION_NOT_FOUND(40401, "会话不存在"),
  MESSAGE_NOT_FOUND(40402, "消息不存在"),
  ATTACHMENT_NOT_FOUND(40409, "附件不存在"),
  CLIENT_MSG_ID_CONFLICT(40901, "幂等键冲突"),
  ATTACHMENT_ALREADY_BOUND(40905, "附件已被消息使用"),
  MESSAGE_RECALL_EXPIRED(40906, "已超过撤回时间窗口");

  private final int code;
  private final String message;

  /** 创建错误码。 */
  MessageErrorCode(int code, String message) {
    this.code = code;
    this.message = message;
  }

  /** 获取错误码数值。 */
  @Override
  public int code() {
    return code;
  }

  /** 获取默认错误描述。 */
  @Override
  public String message() {
    return message;
  }
}
