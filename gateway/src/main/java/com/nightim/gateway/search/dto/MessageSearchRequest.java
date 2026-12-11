package com.nightim.gateway.search.dto;

/** 消息搜索请求。keyword 与各过滤条件至少提供一个； conversationId 为空时在成员全部活跃会话内搜索。 */
public record MessageSearchRequest(
    /** 关键词。 */
    String keyword,
    /** 限定会话 ID。 */
    Long conversationId,
    /** 限定发送者。 */
    Long senderMemberId,
    /** 限定消息类型。 */
    String msgType,
    /** 是否仅附件消息。 */
    Boolean hasAttachment,
    /** 起始时间。 */
    Long startTime,
    /** 结束时间。 */
    Long endTime,
    /** 返回条数上限。 */
    Integer limit,
    /** 分页游标。 */
    String cursor) {}
