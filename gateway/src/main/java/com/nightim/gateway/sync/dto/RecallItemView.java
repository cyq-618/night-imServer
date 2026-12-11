package com.nightim.gateway.sync.dto;

/** 撤回同步补偿条目。messageId 是消息 UUID，recalledAt 为 epoch millis。 */
public record RecallItemView(
    /** 消息 UUID。 */
    String messageId,
    /** 会话内序号。 */
    long seq,
    /** 撤回时间戳。 */
    long recalledAt,
    /** 操作者成员 ID。 */
    long operatorMemberId) {}
