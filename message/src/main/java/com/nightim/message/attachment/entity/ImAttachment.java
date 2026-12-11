package com.nightim.message.attachment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/** 附件元数据。内容存对象存储，这里只保留引用与绑定关系； PENDING -> BOUND 只允许发生一次，绑定后 file_id 不可复用。 */
@TableName("im_attachment")
public class ImAttachment {

  @TableId(type = IdType.AUTO)
  private Long id;

  private Long tenantId;
  private String fileId;
  private Long uploaderMemberId;
  private String storageKey;
  private String fileName;
  private Long fileSize;
  private String contentType;
  private String checksum;
  private String status;
  private Long conversationId;
  private Long messageId;
  private LocalDateTime createdAt;
  private LocalDateTime boundAt;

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

  /** 获取附件 ID。 */
  public String getFileId() {
    return fileId;
  }

  /** 设置附件 ID。 */
  public void setFileId(String fileId) {
    this.fileId = fileId;
  }

  /** 获取上传者成员 ID。 */
  public Long getUploaderMemberId() {
    return uploaderMemberId;
  }

  /** 设置上传者成员 ID。 */
  public void setUploaderMemberId(Long uploaderMemberId) {
    this.uploaderMemberId = uploaderMemberId;
  }

  /** 获取对象存储 Key。 */
  public String getStorageKey() {
    return storageKey;
  }

  /** 设置对象存储 Key。 */
  public void setStorageKey(String storageKey) {
    this.storageKey = storageKey;
  }

  /** 获取文件原名。 */
  public String getFileName() {
    return fileName;
  }

  /** 设置文件原名。 */
  public void setFileName(String fileName) {
    this.fileName = fileName;
  }

  /** 获取文件字节数。 */
  public Long getFileSize() {
    return fileSize;
  }

  /** 设置文件字节数。 */
  public void setFileSize(Long fileSize) {
    this.fileSize = fileSize;
  }

  /** 获取 MIME 类型。 */
  public String getContentType() {
    return contentType;
  }

  /** 设置 MIME 类型。 */
  public void setContentType(String contentType) {
    this.contentType = contentType;
  }

  /** 获取文件校验和。 */
  public String getChecksum() {
    return checksum;
  }

  /** 设置文件校验和。 */
  public void setChecksum(String checksum) {
    this.checksum = checksum;
  }

  /** 获取状态，PENDING 或 BOUND。 */
  public String getStatus() {
    return status;
  }

  /** 设置状态。 */
  public void setStatus(String status) {
    this.status = status;
  }

  /** 获取绑定会话 ID。 */
  public Long getConversationId() {
    return conversationId;
  }

  /** 设置绑定会话 ID。 */
  public void setConversationId(Long conversationId) {
    this.conversationId = conversationId;
  }

  /** 获取绑定消息 ID。 */
  public Long getMessageId() {
    return messageId;
  }

  /** 设置绑定消息 ID。 */
  public void setMessageId(Long messageId) {
    this.messageId = messageId;
  }

  /** 获取创建时间。 */
  public LocalDateTime getCreatedAt() {
    return createdAt;
  }

  /** 设置创建时间。 */
  public void setCreatedAt(LocalDateTime createdAt) {
    this.createdAt = createdAt;
  }

  /** 获取绑定时间。 */
  public LocalDateTime getBoundAt() {
    return boundAt;
  }

  /** 设置绑定时间。 */
  public void setBoundAt(LocalDateTime boundAt) {
    this.boundAt = boundAt;
  }
}
