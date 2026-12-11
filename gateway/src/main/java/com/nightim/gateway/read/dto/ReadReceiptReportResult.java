package com.nightim.gateway.read.dto;

/** 已读上报结果：accepted 为通过校验的条数，recorded 为实际新增事实数。 */
public record ReadReceiptReportResult(
    /** 通过校验的条数。 */
    int acceptedCount,
    /** 实际新增的已读事实数。 */
    int recordedCount) {}
