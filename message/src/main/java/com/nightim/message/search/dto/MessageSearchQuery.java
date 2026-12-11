package com.nightim.message.search.dto;

import java.util.List;

/** 已经过权限过滤的搜索条件。conversationIds 必须是当前成员可见的活跃会话， 调用方不能把客户端传入的会话列表直接透传到 ES。 */
public record MessageSearchQuery(
    /** 租户 ID。 */
    long tenantId,
    /** 已授权的会话 ID 列表。 */
    List<Long> conversationIds,
    /** 关键词。 */
    String keyword,
    /** 发送者成员 ID。 */
    Long senderMemberId,
    /** 消息类型。 */
    String msgType,
    /** 是否含附件。 */
    Boolean hasAttachment,
    /** 起始时间戳（毫秒）。 */
    Long startTime,
    /** 结束时间戳（毫秒）。 */
    Long endTime,
    /** 分页大小。 */
    int limit,
    /** search_after 游标。 */
    List<Object> searchAfter) {}
