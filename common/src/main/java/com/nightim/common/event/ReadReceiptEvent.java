package com.nightim.common.event;

/** 已读回执事件：一条事件表示一个读者读了一条消息。 Connect 按 tenantId:senderId 选择 MQ 队列，Message 消费端校验后推进水位并攒批落库。 */
public record ReadReceiptEvent(
    /** 租户 ID。 */
    long tenantId,
    /** 消息发送者成员 ID，用于分区与校验。 */
    long senderId,
    /** 已读成员 ID，来自连接鉴权身份。 */
    long readerId,
    /** 会话 ID。 */
    long conversationId,
    /** 消息 UUID。 */
    String messageId,
    /** 会话内 seq。 */
    long seq) {}
