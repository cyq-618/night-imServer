package com.nightim.message.sync.dto;

/**
 * 同步返回的可见消息。消息正文仍以 im_message 为唯一权威来源； 客户端按 conversationId + seq 去重排序，seq 不连续不构成补拉依据。
 * 附件消息只返回引用元数据，下载 URL 需凭 fileId 单独申请。 已撤回消息保留 seq 与消息标识，但不返回正文和附件引用；recalledAt 为 epoch millis。
 */
public record SyncMessageView(
    /** 消息 UUID。 */
    String messageId,
    /** 会话 ID。 */
    String conversationId,
    /** 会话内 seq。 */
    long seq,
    /** 发送者成员 ID。 */
    long senderMemberId,
    /** 客户端幂等 ID。 */
    String clientMsgId,
    /** 消息类型。 */
    String msgType,
    /** 文本正文。 */
    String text,
    /** 附件 ID。 */
    String fileId,
    /** 附件文件名。 */
    String fileName,
    /** 附件字节数。 */
    long fileSize,
    /** 附件 MIME 类型。 */
    String contentType,
    /** 附件校验和。 */
    String checksum,
    /** 服务端时间戳（毫秒）。 */
    long serverTimestamp,
    /** 是否已撤回。 */
    boolean recalled,
    /** 撤回时间戳（毫秒）。 */
    Long recalledAt) {}
