package com.nightim.message.message.dto;

/**
 * 一次发送操作的入参。tenant / member / device 全部来自 Connect 的鉴权上下文，不接受客户端自报。 文本消息 text 非空、fileId 为空；附件消息
 * fileId 非空、text 为空。
 */
public record SendMessageCommand(
    /** 租户 ID。 */
    long tenantId,
    /** 发送者成员 ID。 */
    long senderMemberId,
    /** 发送设备 ID。 */
    String deviceId,
    /** 会话 ID。 */
    long conversationId,
    /** 客户端幂等 ID。 */
    String clientMsgId,
    /** 消息类型。 */
    MessageType type,
    /** 文本正文。 */
    String text,
    /** 附件 ID。 */
    String fileId,
    /** 客户端时间戳。 */
    long clientTimestamp) {}
