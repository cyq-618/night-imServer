package com.nightim.message.search.dto;

public record BulkIndexResult(
    /** 成功索引条数。 */
    int indexedCount,
    /** 失败条数。 */
    int failedCount) {}
