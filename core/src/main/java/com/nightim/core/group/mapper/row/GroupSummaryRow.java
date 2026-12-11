package com.nightim.core.group.mapper.row;

import java.time.LocalDateTime;

public class GroupSummaryRow {

  private Long groupId;
  private String name;
  private Long ownerMemberId;
  private String myRole;
  private Long conversationId;
  private Integer memberCount;
  private LocalDateTime createdAt;

  /** 获取群 ID。 */
  public Long getGroupId() {
    return groupId;
  }

  /** 设置群 ID。 */
  public void setGroupId(Long groupId) {
    this.groupId = groupId;
  }

  /** 获取群名称。 */
  public String getName() {
    return name;
  }

  /** 设置群名称。 */
  public void setName(String name) {
    this.name = name;
  }

  /** 获取群主成员 ID。 */
  public Long getOwnerMemberId() {
    return ownerMemberId;
  }

  /** 设置群主成员 ID。 */
  public void setOwnerMemberId(Long ownerMemberId) {
    this.ownerMemberId = ownerMemberId;
  }

  /** 获取当前查看者角色。 */
  public String getMyRole() {
    return myRole;
  }

  /** 设置当前查看者角色。 */
  public void setMyRole(String myRole) {
    this.myRole = myRole;
  }

  /** 获取群会话 ID。 */
  public Long getConversationId() {
    return conversationId;
  }

  /** 设置群会话 ID。 */
  public void setConversationId(Long conversationId) {
    this.conversationId = conversationId;
  }

  /** 获取成员数量。 */
  public Integer getMemberCount() {
    return memberCount;
  }

  /** 设置成员数量。 */
  public void setMemberCount(Integer memberCount) {
    this.memberCount = memberCount;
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
