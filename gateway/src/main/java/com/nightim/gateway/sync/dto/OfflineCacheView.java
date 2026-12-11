package com.nightim.gateway.sync.dto;

import java.util.List;

/** 设备离线缓存快速预览。缓存可被裁剪、过期或写入失败，不保证完整； 客户端仍须用设备游标调用权威增量同步补齐。 */
public record OfflineCacheView(
    /** 会话 ID。 */
    long conversationId,
    /** 已缓存到的序号。 */
    long cachedThroughSeq,
    /** 是否还有更多。 */
    boolean hasMore,
    /** 离线消息列表。 */
    List<SyncMessageView> messages) {}
