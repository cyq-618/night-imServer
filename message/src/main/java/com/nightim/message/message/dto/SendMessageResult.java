package com.nightim.message.message.dto;

/** 持久化结果。DUPLICATE 不返回原始 message_id / seq，只回显客户端原 client_msg_id。 */
public record SendMessageResult(
    /** 发送状态。 */
    SendAckStatus status,
    /** 客户端幂等 ID。 */
    String clientMsgId,
    /** 消息 ID，重复请求为空。 */
    String messageId,
    /** 会话 ID。 */
    String conversationId,
    /** 会话内 seq。 */
    long seq,
    /** 服务端时间戳。 */
    long serverTimestamp) {}
