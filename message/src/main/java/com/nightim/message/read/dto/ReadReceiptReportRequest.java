package com.nightim.message.read.dto;

import java.util.List;

/** HTTP 已读上报请求体。items 为空表示没有可上报项。 */
public record ReadReceiptReportRequest(
    /** 已读上报项列表。 */
    List<ReadReceiptItem> items) {}
