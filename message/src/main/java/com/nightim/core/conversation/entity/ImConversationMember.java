package com.nightim.core.conversation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

@TableName("im_conversation_member")
public class ImConversationMember {

  @TableId(type = IdType.AUTO)
  private Long id;

  private Long tenantId;
  private Long conversationId;
  private Long memberId;
  private LocalDateTime joinedAt;
  private LocalDateTime createdAt;

  /** 获取主键。 */
  public Long getId() {
    return id;
  }

  /** 设置主键。 */
  public void setId(Long id) {
    this.id = id;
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

  /** 获取成员 ID。 */
  public Long getMemberId() {
    return memberId;
  }

  /** 设置成员 ID。 */
  public void setMemberId(Long memberId) {
    this.memberId = memberId;
  }

  /** 获取加入会话时间。 */
  public LocalDateTime getJoinedAt() {
    return joinedAt;
  }

  /** 设置加入会话时间。 */
  public void setJoinedAt(LocalDateTime joinedAt) {
    this.joinedAt = joinedAt;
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
