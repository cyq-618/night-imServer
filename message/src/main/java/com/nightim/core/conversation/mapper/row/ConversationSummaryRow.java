package com.nightim.core.conversation.mapper.row;

import java.time.LocalDateTime;

public class ConversationSummaryRow {

  private Long conversationId;
  private String conversationType;
  private Long groupId;
  private String groupName;
  private Integer memberCount;
  private Long lastSeq;
  private LocalDateTime createdAt;
  private LocalDateTime updatedAt;

  /** 获取会话 ID。 */
  public Long getConversationId() {
    return conversationId;
  }

  /** 设置会话 ID。 */
  public void setConversationId(Long conversationId) {
    this.conversationId = conversationId;
  }

  /** 获取会话类型。 */
  public String getConversationType() {
    return conversationType;
  }

  /** 设置会话类型。 */
  public void setConversationType(String conversationType) {
    this.conversationType = conversationType;
  }

  /** 获取群 ID。 */
  public Long getGroupId() {
    return groupId;
  }

  /** 设置群 ID。 */
  public void setGroupId(Long groupId) {
    this.groupId = groupId;
  }

  /** 获取群名称。 */
  public String getGroupName() {
    return groupName;
  }

  /** 设置群名称。 */
  public void setGroupName(String groupName) {
    this.groupName = groupName;
  }

  /** 获取成员数量。 */
  public Integer getMemberCount() {
    return memberCount;
  }

  /** 设置成员数量。 */
  public void setMemberCount(Integer memberCount) {
    this.memberCount = memberCount;
  }

  /** 获取会话最新 seq。 */
  public Long getLastSeq() {
    return lastSeq;
  }

  /** 设置会话最新 seq。 */
  public void setLastSeq(Long lastSeq) {
    this.lastSeq = lastSeq;
  }

  /** 获取创建时间。 */
  public LocalDateTime getCreatedAt() {
    return createdAt;
  }

  /** 设置创建时间。 */
  public void setCreatedAt(LocalDateTime createdAt) {
    this.createdAt = createdAt;
  }

  /** 获取更新时间。 */
  public LocalDateTime getUpdatedAt() {
    return updatedAt;
  }

  /** 设置更新时间。 */
  public void setUpdatedAt(LocalDateTime updatedAt) {
    this.updatedAt = updatedAt;
  }
}
