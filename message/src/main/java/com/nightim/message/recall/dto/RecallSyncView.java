package com.nightim.message.recall.dto;

import java.util.List;

/**
 * 撤回同步补偿结果。scannedThroughRecalledAt 表示该时间点（含）之前的撤回记录 已经完整返回；同一毫秒的撤回可能被分页边界重新返回，客户端按 messageId 幂等处理。
 */
public record RecallSyncView(
    /** 会话 ID。 */
    long conversationId,
    /** 撤回记录列表。 */
    List<RecallItemView> items,
    /** 已完整扫描到的撤回时间。 */
    long scannedThroughRecalledAt) {}
