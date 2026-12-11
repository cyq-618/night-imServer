package com.nightim.gateway.sync.dto;

import java.util.List;

/** 撤回同步补偿结果。scannedThroughRecalledAt 表示该时间点（含）之前的撤回记录 已完整返回；同毫秒边界可能重复返回，客户端按 messageId 幂等处理。 */
public record RecallSyncView(
    /** 会话 ID。 */
    long conversationId,
    /** 撤回条目列表。 */
    List<RecallItemView> items,
    /** 已扫描到的撤回时间戳。 */
    long scannedThroughRecalledAt) {}
