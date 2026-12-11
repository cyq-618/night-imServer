package com.nightim.message.conversation.mapper.row;

/** 设备同步水位清单行：只返回会话标识、类型与权威 last_seq， 不携带会话标题等展示信息，避免同步接口与 Core 的会话列表职责重叠。 */
public class ConversationWatermarkRow {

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
