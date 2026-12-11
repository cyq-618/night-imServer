package com.nightim.message.recall.dto;

/** 撤回同步补偿条目。客户端按 messageId 幂等应用，不因重复拉取而重复处理。 */
public record RecallItemView(
    /** 消息 UUID。 */
    String messageId,
    /** 会话内 seq。 */
    long seq,
    /** 撤回时间（epoch millis）。 */
    long recalledAt,
    /** 撤回操作者成员 ID。 */
    long operatorMemberId) {}
