package com.nightim.message.conversation.mapper.row;

public class ConversationRow {

  private Long id;
  private String conversationType;
  private Long lastSeq;

  /** 获取会话 ID。 */
  public Long getId() {
    return id;
  }

  /** 设置会话 ID。 */
  public void setId(Long id) {
    this.id = id;
  }

  /** 获取会话类型。 */
  public String getConversationType() {
    return conversationType;
  }

  /** 设置会话类型。 */
  public void setConversationType(String conversationType) {
    this.conversationType = conversationType;
  }

  /** 获取最新 seq。 */
  public Long getLastSeq() {
    return lastSeq;
  }

  /** 设置最新 seq。 */
  public void setLastSeq(Long lastSeq) {
    this.lastSeq = lastSeq;
  }
}
