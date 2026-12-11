package com.nightim.message.read.mapper.row;

/** 会话未读水位查询行：会话最新 seq 与当前成员已读水位。 */
public class UnreadCursorRow {

  private Long conversationId;
  private Long lastSeq;
  private Long lastReadSeq;

  /** 获取会话 ID。 */
  public Long getConversationId() {
    return conversationId;
  }

  /** 设置会话 ID。 */
  public void setConversationId(Long conversationId) {
    this.conversationId = conversationId;
  }

  /** 获取会话最新 seq。 */
  public Long getLastSeq() {
    return lastSeq;
  }

  /** 设置会话最新 seq。 */
  public void setLastSeq(Long lastSeq) {
    this.lastSeq = lastSeq;
  }

  /** 获取成员已读水位。 */
  public Long getLastReadSeq() {
    return lastReadSeq;
  }

  /** 设置成员已读水位。 */
  public void setLastReadSeq(Long lastReadSeq) {
    this.lastReadSeq = lastReadSeq;
  }
}
