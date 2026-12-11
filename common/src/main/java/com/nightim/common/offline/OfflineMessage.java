package com.nightim.common.offline;

/** 设备维度离线消息内容快照。字段与 PushMessage 对齐，保证离线同步阶段 无需再回表即可渲染；消息正文仍以 im_message 为权威，本记录可丢、可重建。 */
public record OfflineMessage(
    /** 副本去重标识。 */
    String copyId,
    /** 消息 ID。 */
    String messageId,
    /** 会话 ID。 */
    String conversationId,
    /** 会话类型。 */
    String conversationType,
    /** 会话内序号。 */
    long seq,
    /** 发送者成员 ID。 */
    long senderMemberId,
    /** 客户端消息 ID。 */
    String clientMsgId,
    /** 消息类型。 */
    String msgType,
    /** 消息正文。 */
    String text,
    /** 附件文件 ID。 */
    String fileId,
    /** 附件文件名。 */
    String fileName,
    /** 附件字节数。 */
    long fileSize,
    /** 附件内容类型。 */
    String contentType,
    /** 附件校验和。 */
    String checksum,
    /** 客户端时间戳。 */
    long clientTimestamp,
    /** 服务端时间戳。 */
    long serverTimestamp) {}
