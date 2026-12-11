package com.nightim.message.sync.dto;

import java.util.List;

/**
 * 单会话增量同步结果。
 *
 * <p>{@code scannedThroughSeq} 表示服务端已经完整检查到的会话位置：只要 seq 不大于它，
 * 无论客户端是否收到消息，都不应再视为缺口。客户端持久化本页消息后再推进自己的设备游标； 服务端不保存设备游标（{@code im_device_sync_cursor} 仍待设计）。
 */
public record ConversationSyncView(
    /** 会话 ID。 */
    long conversationId,
    /** 会话类型。 */
    String conversationType,
    /** 会话最新 seq。 */
    long conversationLastSeq,
    /** 已完整扫描到的 seq。 */
    long scannedThroughSeq,
    /** 是否还有下一页。 */
    boolean hasMore,
    /** 本页消息。 */
    List<SyncMessageView> messages) {}
