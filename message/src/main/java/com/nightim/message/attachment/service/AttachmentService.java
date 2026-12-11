package com.nightim.message.attachment.service;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.message.attachment.config.AttachmentProperties;
import com.nightim.message.attachment.dto.AttachmentDescriptor;
import com.nightim.message.attachment.dto.DownloadUrlView;
import com.nightim.message.attachment.dto.UploadCredentialCommand;
import com.nightim.message.attachment.dto.UploadCredentialView;
import com.nightim.message.attachment.entity.ImAttachment;
import com.nightim.message.attachment.mapper.ImAttachmentMapper;
import com.nightim.message.attachment.storage.AttachmentStorage;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.error.MessageErrorCode;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 附件边界：签发上传凭证、校验下载权限、发送时解析待绑定附件。 附件内容不经过本服务；这里只维护 im_attachment 引用与权限。 */
@Service
public class AttachmentService {

  private static final int MAX_FILE_NAME_LENGTH = 255;
  private static final int MAX_CONTENT_TYPE_LENGTH = 128;
  private static final int MAX_CHECKSUM_LENGTH = 128;
  private static final int MAX_FILE_ID_LENGTH = 36;
  private static final String STATUS_PENDING = "PENDING";
  private static final String STATUS_BOUND = "BOUND";

  private final ImAttachmentMapper attachmentMapper;
  private final MessageConversationMapper conversationMapper;
  private final AttachmentStorage storage;
  private final AttachmentProperties properties;

  /** 创建附件服务。 */
  public AttachmentService(
      ImAttachmentMapper attachmentMapper,
      MessageConversationMapper conversationMapper,
      AttachmentStorage storage,
      AttachmentProperties properties) {
    this.attachmentMapper = attachmentMapper;
    this.conversationMapper = conversationMapper;
    this.storage = storage;
    this.properties = properties;
  }

  /** 申请上传凭证：服务端生成 fileId 与 storageKey，先预签名再落 PENDING； 对象存储未配置或签名失败时不留下无效记录。 */
  public UploadCredentialView createUploadCredential(
      long tenantId, long memberId, UploadCredentialCommand command) {
    if (tenantId <= 0 || memberId <= 0 || command == null) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    String fileName = requireText(command.fileName(), MAX_FILE_NAME_LENGTH);
    String contentType = requireText(command.contentType(), MAX_CONTENT_TYPE_LENGTH);
    Long fileSize = command.fileSize();
    if (fileSize == null || fileSize <= 0 || fileSize > properties.maxFileSize()) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    String checksum = optionalText(command.checksum(), MAX_CHECKSUM_LENGTH);

    String fileId = UUID.randomUUID().toString();
    String storageKey = "attachments/" + tenantId + "/" + fileId;
    String uploadUrl = storage.presignUpload(storageKey, contentType);

    ImAttachment attachment = new ImAttachment();
    attachment.setTenantId(tenantId);
    attachment.setFileId(fileId);
    attachment.setUploaderMemberId(memberId);
    attachment.setStorageKey(storageKey);
    attachment.setFileName(fileName);
    attachment.setFileSize(fileSize);
    attachment.setContentType(contentType);
    attachment.setChecksum(checksum);
    attachment.setStatus(STATUS_PENDING);
    if (attachmentMapper.insert(attachment) != 1) {
      throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
    }
    return new UploadCredentialView(
        fileId, uploadUrl, contentType, expiresAt(properties.uploadTtl().toMillis()));
  }

  /** 下载 URL 权限：上传者始终可下载；绑定消息后，会话成员也可下载。 PENDING 阶段只允许上传者，避免未发送的附件被他人提前读取。 */
  public DownloadUrlView downloadUrl(long tenantId, long memberId, String fileId) {
    if (tenantId <= 0 || memberId <= 0 || !validFileId(fileId)) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    ImAttachment attachment = attachmentMapper.selectByFileId(tenantId, fileId);
    if (attachment == null) {
      throw new BusinessException(MessageErrorCode.ATTACHMENT_NOT_FOUND);
    }
    if (!canDownload(attachment, memberId)) {
      throw new BusinessException(MessageErrorCode.ATTACHMENT_FORBIDDEN);
    }
    String downloadUrl =
        storage.presignDownload(attachment.getStorageKey(), attachment.getFileName());
    return new DownloadUrlView(
        attachment.getFileId(),
        attachment.getFileName(),
        attachment.getFileSize() == null ? 0L : attachment.getFileSize(),
        attachment.getContentType(),
        downloadUrl,
        expiresAt(properties.downloadTtl().toMillis()));
  }

  /** 发送前解析：只接受上传者本人且仍为 PENDING 的附件。 真正的"只能绑定一次"由事务内的条件 UPDATE 仲裁，这里只做快速失败。 */
  public AttachmentDescriptor requirePendingForSend(long tenantId, long memberId, String fileId) {
    if (!validFileId(fileId)) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    ImAttachment attachment = attachmentMapper.selectByFileId(tenantId, fileId);
    if (attachment == null) {
      throw new BusinessException(MessageErrorCode.ATTACHMENT_NOT_FOUND);
    }
    if (attachment.getUploaderMemberId() == null || attachment.getUploaderMemberId() != memberId) {
      throw new BusinessException(MessageErrorCode.ATTACHMENT_FORBIDDEN);
    }
    if (!STATUS_PENDING.equals(attachment.getStatus())) {
      throw new BusinessException(MessageErrorCode.ATTACHMENT_ALREADY_BOUND);
    }
    return new AttachmentDescriptor(
        attachment.getFileId(),
        attachment.getFileName(),
        attachment.getFileSize() == null ? 0L : attachment.getFileSize(),
        attachment.getContentType(),
        attachment.getChecksum());
  }

  /** 上传者始终可下载；已绑定且下载者是会话成员时才放行其他人。 */
  private boolean canDownload(ImAttachment attachment, long memberId) {
    if (attachment.getUploaderMemberId() != null && attachment.getUploaderMemberId() == memberId) {
      return true;
    }
    if (!STATUS_BOUND.equals(attachment.getStatus()) || attachment.getConversationId() == null) {
      return false;
    }
    return conversationMapper.countMember(
            attachment.getTenantId(), attachment.getConversationId(), memberId)
        > 0;
  }

  /** 校验必填文本长度，非法时抛 40001。 */
  private static String requireText(String value, int maxLength) {
    if (value == null || value.isBlank() || value.length() > maxLength) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return value;
  }

  /** 校验可选文本长度，空值归一为 null。 */
  private static String optionalText(String value, int maxLength) {
    if (value == null || value.isBlank()) {
      return null;
    }
    if (value.length() > maxLength) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return value;
  }

  /** 判断附件 ID 非空且不超过 36 字符。 */
  private static boolean validFileId(String fileId) {
    return fileId != null && !fileId.isBlank() && fileId.length() <= MAX_FILE_ID_LENGTH;
  }

  /** 按 TTL 计算绝对过期时间戳。 */
  private static long expiresAt(long ttlMillis) {
    return System.currentTimeMillis() + ttlMillis;
  }
}
