package com.nightim.message.read.dto;

/** 已读回执上报结果：accepted 为去重且通过校验的条数，recorded 为实际新增事实数。 */
public record ReadReceiptReportResult(
    /** 去重且通过校验的条数。 */
    int acceptedCount,
    /** 实际新增的已读事实数。 */
    int recordedCount) {}
