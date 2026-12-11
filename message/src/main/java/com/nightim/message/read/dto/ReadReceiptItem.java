package com.nightim.message.read.dto;

/** HTTP 已读上报的单项：消息 UUID 与会话内 seq。 */
public record ReadReceiptItem(
    /** 消息 UUID。 */
    String messageId,
    /** 会话内 seq。 */
    long seq) {}
