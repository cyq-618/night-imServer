package com.nightim.common.event;

import java.util.List;

/**
 * 事务提交后发布的轻量消息事件，也是 Message -> Dispatch 的跨服务契约。 群聊不再按接收人逐条发布，而是一片接收成员一条事件： copyId = message_uuid +
 * "|G|" + shardIndex（群聊）或 "|S|" + shardIndex（单聊）。 targetMemberId 保留为片内第一个成员，供未升级的 Dispatch 消费；新
 * Dispatch 优先读 targetMemberIds。副本不入库，只用于 Dispatch 投递；MQ 漏发由会话资格式可见性从权威正文补齐。
 */
public record MessageCreatedEvent(
    /** 副本去重标识。 */
    String copyId,
    /** 消息数值主键。 */
    long messageId,
    /** 消息 UUID。 */
    String messageUuid,
    /** 租户 ID。 */
    long tenantId,
    /** 会话 ID。 */
    long conversationId,
    /** 会话类型。 */
    String conversationType,
    /** 会话内序号。 */
    long seq,
    /** 发送者成员 ID。 */
    long senderMemberId,
    /** 发送来源设备 ID。 */
    String originDeviceId,
    /** 客户端消息 ID。 */
    String clientMsgId,
    /** 消息类型。 */
    String msgType,
    /** 消息正文。 */
    String text,
    /** 附件文件 ID。 */
    String fileId,
    /** 附件文件名。 */
    String fileName,
    /** 附件字节数。 */
    long fileSize,
    /** 附件内容类型。 */
    String contentType,
    /** 附件校验和。 */
    String checksum,
    /** 客户端时间戳。 */
    long clientTimestamp,
    /** 服务端时间戳。 */
    long serverTimestamp,
    /** 片内首个接收成员，兼容旧消费方。 */
    long targetMemberId,
    /** 分片接收成员列表。 */
    List<Long> targetMemberIds,
    /** 分片序号。 */
    int shardIndex,
    /** 分片总数。 */
    int totalShards) {

  /** 规范化接收成员列表。 */
  public MessageCreatedEvent {
    targetMemberIds = targetMemberIds == null ? List.of() : List.copyOf(targetMemberIds);
  }

  /** 新格式事件使用分片成员列表；旧格式事件只有 targetMemberId，滚动升级期间继续兼容。 */
  public List<Long> effectiveTargetMemberIds() {
    if (!targetMemberIds.isEmpty()) {
      return targetMemberIds;
    }
    return targetMemberId > 0 ? List.of(targetMemberId) : List.of();
  }
}
