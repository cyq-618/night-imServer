package com.nightim.message.search.dto;

/** 搜索请求。conversationId 为空时在成员全部活跃会话内搜索； 其余字段全部可选，但至少需要一个真正的过滤条件（关键词/发送人/类型/附件/时间）。 */
public record MessageSearchRequest(
    /** 关键词。 */
    String keyword,
    /** 限定会话 ID。 */
    Long conversationId,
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
    Integer limit,
    /** 翻页游标。 */
    String cursor) {}
