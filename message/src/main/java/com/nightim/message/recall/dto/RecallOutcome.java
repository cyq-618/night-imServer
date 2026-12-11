package com.nightim.message.recall.dto;

/** 撤回事务结果，供编排层决定是否在提交后发布实时事件。 newlyRecalled=false 表示幂等命中或并发撤回，不能重复发布事件。 */
public record RecallOutcome(
    /** 租户 ID。 */
    long tenantId,
    /** 消息 UUID。 */
    String messageUuid,
    /** 会话 ID。 */
    long conversationId,
    /** 会话内 seq。 */
    long seq,
    /** 发送者成员 ID。 */
    long senderMemberId,
    /** 撤回操作者成员 ID。 */
    long operatorMemberId,
    /** 撤回时间（epoch millis）。 */
    long recalledAt,
    /** 是否本次新撤回。 */
    boolean newlyRecalled) {}
