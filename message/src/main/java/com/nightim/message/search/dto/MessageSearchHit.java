package com.nightim.message.search.dto;

/** 搜索命中项。snippet 中的 [[H]]/[[/H]] 是命中标记，由前端转义后再替换为高亮标签。 */
public record MessageSearchHit(
    /** 消息 UUID。 */
    String messageId,
    /** 会话 ID。 */
    long conversationId,
    /** 会话类型。 */
    String conversationType,
    /** 会话内 seq。 */
    long seq,
    /** 发送者成员 ID。 */
    long senderMemberId,
    /** 消息类型。 */
    String msgType,
    /** 命中片段。 */
    String snippet,
    /** 附件文件名。 */
    String fileName,
    /** 附件字节数。 */
    Long fileSize,
    /** 附件 MIME 类型。 */
    String contentType,
    /** 创建时间戳（毫秒）。 */
    long createdAt) {}
