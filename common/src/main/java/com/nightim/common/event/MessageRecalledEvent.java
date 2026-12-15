package com.nightim.common.event;

import java.util.List;

/**
 * 消息撤回事件，也是 Message -> Dispatch 的跨服务契约。 一条事件对应一条被撤回的消息，targetMemberIds 是当前会话的全部接收成员（含发送者，
 * 用于发送者其他设备回声）；副本不入库，实时推送失败由撤回同步补偿接口兜底。
 */
public record MessageRecalledEvent(
    /** 事件唯一标识。 */
    String eventId,
    /** 租户 ID。 */
    long tenantId,
    /** 会话 ID。 */
    long conversationId,
    /** 会话类型。 */
    String conversationType,
    /** 被撤回消息 UUID。 */
    String messageUuid,
    /** 消息会话内序号。 */
    long seq,
    /** 原发送者成员 ID。 */
    long senderMemberId,
    /** 撤回操作者成员 ID。 */
    long operatorMemberId,
    /** 撤回时间戳。 */
    long recalledAt,
    /** 接收成员列表。 */
    List<Long> targetMemberIds) {

  /** 规范化接收成员列表：缺失时按空表处理，避免下游 for-each 空指针。 */
  public MessageRecalledEvent {
    targetMemberIds = targetMemberIds == null ? List.of() : List.copyOf(targetMemberIds);
  }
}
