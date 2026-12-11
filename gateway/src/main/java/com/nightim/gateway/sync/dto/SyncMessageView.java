package com.nightim.gateway.sync.dto;

/**
 * 同步返回的可见消息。客户端按 conversationId + seq 去重排序； seq 不连续不构成消息缺失，补拉与否由服务端 scannedThroughSeq 判定。
 * 附件消息只带引用元数据，下载 URL 需单独申请。 已撤回消息保留 seq 与消息标识，但不返回正文和附件引用；recalledAt 为 epoch millis。
 */
public record SyncMessageView(
    /** 消息 UUID。 */
    String messageId,
    /** 会话 ID。 */
    String conversationId,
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
    /** 附件大小。 */
    long fileSize,
    /** 附件 MIME 类型。 */
    String contentType,
    /** 附件校验和。 */
    String checksum,
    /** 服务端时间戳。 */
    long serverTimestamp,
    /** 是否已撤回。 */
    boolean recalled,
    /** 撤回时间戳。 */
    Long recalledAt) {}
