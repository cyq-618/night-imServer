package com.nightim.gateway.read.dto;

import java.util.List;

/** 已读上报请求体。conversationId 在路径上，身份从 access token 取。 */
public record ReadReceiptReportRequest(
    /** 已读条目列表。 */
    List<Item> items) {

  /** 单条已读上报项。 */
  public record Item(
      /** 消息 UUID。 */
      String messageId,
      /** 会话内序号。 */
      long seq) {}
}
