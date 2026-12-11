package com.nightim.gateway.sync.dto;

import java.util.List;

/** 单会话增量同步结果。scannedThroughSeq 表示服务端已完整检查到的位置， 客户端持久化本页后再推进自己的设备游标。 */
public record ConversationSyncView(
    /** 会话 ID。 */
    long conversationId,
    /** 会话类型。 */
    String conversationType,
    /** 会话最新序号。 */
    long conversationLastSeq,
    /** 服务端已完整检查到的序号。 */
    long scannedThroughSeq,
    /** 是否还有更多。 */
    boolean hasMore,
    /** 本页消息列表。 */
    List<SyncMessageView> messages) {}
