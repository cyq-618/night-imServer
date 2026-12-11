package com.nightim.core.conversation.mapper.row;

public class ConversationPeerRow {

  private Long conversationId;
  private Long memberId;
  private String displayName;
  private String avatarUrl;

  /** 获取会话 ID。 */
  public Long getConversationId() {
    return conversationId;
  }

  /** 设置会话 ID。 */
  public void setConversationId(Long conversationId) {
    this.conversationId = conversationId;
  }

  /** 获取成员 ID。 */
  public Long getMemberId() {
    return memberId;
  }

  /** 设置成员 ID。 */
  public void setMemberId(Long memberId) {
    this.memberId = memberId;
  }

  /** 获取显示名称。 */
  public String getDisplayName() {
    return displayName;
  }

  /** 设置显示名称。 */
  public void setDisplayName(String displayName) {
    this.displayName = displayName;
  }

  /** 获取头像地址。 */
  public String getAvatarUrl() {
    return avatarUrl;
  }

  /** 设置头像地址。 */
  public void setAvatarUrl(String avatarUrl) {
    this.avatarUrl = avatarUrl;
  }
}
