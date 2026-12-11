package com.nightim.message.search.dto;

/** 历史重建按会话 + seq 分批。hasMore=true 时调用方用 scannedThroughSeq 继续， 不能跳过分页边界，否则历史消息会永久缺失。 */
public record MessageReindexResult(
    /** 成功索引条数。 */
    int indexedCount,
    /** 失败条数。 */
    int failedCount,
    /** 已扫描到的 seq。 */
    long scannedThroughSeq,
    /** 是否还有下一批。 */
    boolean hasMore) {}
