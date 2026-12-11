package com.nightim.message.search.dto;

import java.util.List;

public record MessageSearchPage(
    /** 命中列表。 */
    List<MessageSearchHit> items,
    /** 下一页游标，无更多时为 null。 */
    String nextCursor) {}
