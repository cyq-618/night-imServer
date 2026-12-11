package com.nightim.message.sync.dto;

import java.util.List;

/**
 * 设备维度离线缓存读结果。该接口只是重连后的快速预览路径： 缓存可能被裁剪、TTL 过期或写入失败，不保证完整； 客户端仍须用设备游标调用权威增量同步接口补齐，并按 conversationId
 * + seq 去重。
 */
public record OfflineCacheView(
    /** 会话 ID。 */
    long conversationId,
    /** 缓存覆盖到的 seq。 */
    long cachedThroughSeq,
    /** 是否还有更多缓存。 */
    boolean hasMore,
    /** 缓存消息。 */
    List<SyncMessageView> messages) {}
