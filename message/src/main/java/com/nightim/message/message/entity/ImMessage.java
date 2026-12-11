package com.nightim.message.message.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("im_message")
public class ImMessage {

  @TableId(type = IdType.AUTO)
  private Long id;

  private String messageUuid;
  private Long tenantId;
  private Long conversationId;
  private Long seq;
  private Long senderMemberId;
  private String clientMsgId;
  private String msgType;
  private String payloadJson;
  private LocalDateTime recalledAt;
  private Long recalledByMemberId;
  private LocalDateTime createdAt;

  /** 获取主键。 */
  public Long getId() {
    return id;
  }

  /** 设置主键。 */
  public void setId(Long id) {
    this.id = id;
  }

  /** 获取消息 UUID。 */
  public String getMessageUuid() {
    return messageUuid;
  }

  /** 设置消息 UUID。 */
  public void setMessageUuid(String messageUuid) {
    this.messageUuid = messageUuid;
  }

  /** 获取租户 ID。 */
  public Long getTenantId() {
    return tenantId;
  }

  /** 设置租户 ID。 */
  public void setTenantId(Long tenantId) {
    this.tenantId = tenantId;
  }

  /** 获取会话 ID。 */
  public Long getConversationId() {
    return conversationId;
  }

  /** 设置会话 ID。 */
  public void setConversationId(Long conversationId) {
    this.conversationId = conversationId;
  }

  /** 获取会话内 seq。 */
  public Long getSeq() {
    return seq;
  }

  /** 设置会话内 seq。 */
  public void setSeq(Long seq) {
    this.seq = seq;
  }

  /** 获取发送者成员 ID。 */
  public Long getSenderMemberId() {
    return senderMemberId;
  }

  /** 设置发送者成员 ID。 */
  public void setSenderMemberId(Long senderMemberId) {
    this.senderMemberId = senderMemberId;
  }

  /** 获取客户端幂等 ID。 */
  public String getClientMsgId() {
    return clientMsgId;
  }

  /** 设置客户端幂等 ID。 */
  public void setClientMsgId(String clientMsgId) {
    this.clientMsgId = clientMsgId;
  }

  /** 获取消息类型。 */
  public String getMsgType() {
    return msgType;
  }

  /** 设置消息类型。 */
  public void setMsgType(String msgType) {
    this.msgType = msgType;
  }

  /** 获取正文 JSON。 */
  public String getPayloadJson() {
    return payloadJson;
  }

  /** 设置正文 JSON。 */
  public void setPayloadJson(String payloadJson) {
    this.payloadJson = payloadJson;
  }

  /** 获取撤回时间。 */
  public LocalDateTime getRecalledAt() {
    return recalledAt;
  }

  /** 设置撤回时间。 */
  public void setRecalledAt(LocalDateTime recalledAt) {
    this.recalledAt = recalledAt;
  }

  /** 获取撤回操作者成员 ID。 */
  public Long getRecalledByMemberId() {
    return recalledByMemberId;
  }

  /** 设置撤回操作者成员 ID。 */
  public void setRecalledByMemberId(Long recalledByMemberId) {
    this.recalledByMemberId = recalledByMemberId;
  }

  /** 获取创建时间。 */
  public LocalDateTime getCreatedAt() {
    return createdAt;
  }

  /** 设置创建时间。 */
  public void setCreatedAt(LocalDateTime createdAt) {
    this.createdAt = createdAt;
  }
}
