package com.nightim.gateway.read.dto;

import java.util.List;

/** 一条消息的已读汇总：已读人数与成员 ID 列表。 不返回逐用户 read_at，也不提供未读名单。 */
public record ReadReceiptView(
    /** 已读成员数。 */
    long readCount,
    /** 已读成员 ID（字符串形式）。 */
    List<String> memberIds) {}
