package com.nightim.gateway.search.dto;

import java.util.List;

public record MessageSearchResponse(
    /** 命中消息列表。 */
    List<MessageSearchItem> items,
    /** 下一页游标，空表示结束。 */
    String nextCursor) {}
