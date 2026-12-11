package com.nightim.message.read.mapper;

/** 已读回执写入项。messageId 是 im_message.id（数值主键），不是 message_uuid。 */
public class ReadReceiptFact {

  private final Long tenantId;
  private final Long messageId;
  private final Long recipientMemberId;

  /** 创建已读事实插入项。 */
  public ReadReceiptFact(Long tenantId, Long messageId, Long recipientMemberId) {
    this.tenantId = tenantId;
    this.messageId = messageId;
    this.recipientMemberId = recipientMemberId;
  }

  /** 获取租户 ID。 */
  public Long getTenantId() {
    return tenantId;
  }

  /** 获取消息 ID。 */
  public Long getMessageId() {
    return messageId;
  }

  /** 获取接收成员 ID。 */
  public Long getRecipientMemberId() {
    return recipientMemberId;
  }
}
