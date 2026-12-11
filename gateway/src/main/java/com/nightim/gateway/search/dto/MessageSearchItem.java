package com.nightim.gateway.search.dto;

/** snippet 中的 [[H]]/[[/H]] 是命中标记，前端必须先转义文本再替换为高亮标签。 */
public record MessageSearchItem(
    /** 消息 UUID。 */
    String messageId,
    /** 会话 ID。 */
    long conversationId,
    /** 会话类型。 */
    String conversationType,
    /** 会话内序号。 */
    long seq,
    /** 发送者成员 ID。 */
    long senderMemberId,
    /** 消息类型。 */
    String msgType,
    /** 命中片段，带高亮标记。 */
    String snippet,
    /** 附件文件名。 */
    String fileName,
    /** 附件大小。 */
    Long fileSize,
    /** 附件 MIME 类型。 */
    String contentType,
    /** 创建时间戳。 */
    long createdAt) {}
