package com.nightim.message.attachment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.message.attachment.config.AttachmentProperties;
import com.nightim.message.attachment.dto.AttachmentDescriptor;
import com.nightim.message.attachment.dto.DownloadUrlView;
import com.nightim.message.attachment.dto.UploadCredentialCommand;
import com.nightim.message.attachment.dto.UploadCredentialView;
import com.nightim.message.attachment.entity.ImAttachment;
import com.nightim.message.attachment.mapper.ImAttachmentMapper;
import com.nightim.message.attachment.storage.AttachmentStorage;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AttachmentServiceTest {

  private final ImAttachmentMapper attachmentMapper = mock(ImAttachmentMapper.class);
  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final AttachmentStorage storage = mock(AttachmentStorage.class);
  private final AttachmentProperties properties =
      new AttachmentProperties(
          "http://127.0.0.1:9000",
          "us-east-1",
          "ak",
          "sk",
          "bucket",
          true,
          Duration.ofMinutes(15),
          Duration.ofMinutes(10),
          1024L);
  private final AttachmentService service =
      new AttachmentService(attachmentMapper, conversationMapper, storage, properties);

  @Test
  void issuesUploadCredentialAndStoresPendingReference() {
    when(storage.presignUpload(anyString(), eq("image/png"))).thenReturn("https://storage/upload");
    when(attachmentMapper.insert(any(ImAttachment.class))).thenReturn(1);

    UploadCredentialView view =
        service.createUploadCredential(
            1L, 10L, new UploadCredentialCommand("photo.png", 1024L, "image/png", "sha256-abc"));

    assertThat(view.fileId()).hasSize(36);
    assertThat(view.uploadUrl()).isEqualTo("https://storage/upload");
    assertThat(view.contentType()).isEqualTo("image/png");
    assertThat(view.expiresAt()).isGreaterThan(System.currentTimeMillis());

    ArgumentCaptor<ImAttachment> captor = ArgumentCaptor.forClass(ImAttachment.class);
    verify(attachmentMapper).insert(captor.capture());
    ImAttachment saved = captor.getValue();
    assertThat(saved.getTenantId()).isEqualTo(1L);
    assertThat(saved.getUploaderMemberId()).isEqualTo(10L);
    assertThat(saved.getStatus()).isEqualTo("PENDING");
    assertThat(saved.getStorageKey()).isEqualTo("attachments/1/" + saved.getFileId());
    assertThat(saved.getFileName()).isEqualTo("photo.png");
    assertThat(saved.getFileSize()).isEqualTo(1024L);
    assertThat(saved.getContentType()).isEqualTo("image/png");
    assertThat(saved.getChecksum()).isEqualTo("sha256-abc");
    verify(storage).presignUpload("attachments/1/" + saved.getFileId(), "image/png");
  }

  @Test
  void rejectsInvalidUploadArgumentsBeforeSigningOrWriting() {
    assertInvalid(new UploadCredentialCommand(" ", 1024L, "image/png", null));
    assertInvalid(new UploadCredentialCommand("photo.png", null, "image/png", null));
    assertInvalid(new UploadCredentialCommand("photo.png", 0L, "image/png", null));
    assertInvalid(new UploadCredentialCommand("photo.png", 1025L, "image/png", null));
    assertInvalid(new UploadCredentialCommand("photo.png", 1024L, " ", null));
    assertInvalid(new UploadCredentialCommand("photo.png", 1024L, "image/png", "x".repeat(129)));

    verifyNoInteractions(storage, attachmentMapper);
  }

  @Test
  void downloadAllowsUploaderWhileStillPending() {
    when(attachmentMapper.selectByFileId(1L, "file-1"))
        .thenReturn(attachment("file-1", 10L, "PENDING", null));
    when(storage.presignDownload("attachments/1/file-1", "photo.png"))
        .thenReturn("https://storage/download");

    DownloadUrlView view = service.downloadUrl(1L, 10L, "file-1");

    assertThat(view.downloadUrl()).isEqualTo("https://storage/download");
    assertThat(view.fileName()).isEqualTo("photo.png");
    assertThat(view.fileSize()).isEqualTo(1024L);
    assertThat(view.expiresAt()).isGreaterThan(System.currentTimeMillis());
    verifyNoInteractions(conversationMapper);
  }

  @Test
  void pendingAttachmentIsHiddenFromOtherMembers() {
    when(attachmentMapper.selectByFileId(1L, "file-1"))
        .thenReturn(attachment("file-1", 10L, "PENDING", null));

    assertBusinessError(() -> service.downloadUrl(1L, 11L, "file-1"), 40305);
    verify(storage, never()).presignDownload(anyString(), anyString());
  }

  @Test
  void boundAttachmentIsDownloadableByConversationMember() {
    when(attachmentMapper.selectByFileId(1L, "file-1"))
        .thenReturn(attachment("file-1", 10L, "BOUND", 200L));
    when(conversationMapper.countMember(1L, 200L, 11L)).thenReturn(1);
    when(storage.presignDownload(anyString(), anyString())).thenReturn("https://storage/download");

    DownloadUrlView view = service.downloadUrl(1L, 11L, "file-1");

    assertThat(view.downloadUrl()).isEqualTo("https://storage/download");
    verify(conversationMapper).countMember(1L, 200L, 11L);
  }

  @Test
  void boundAttachmentStillRejectsOutsider() {
    when(attachmentMapper.selectByFileId(1L, "file-1"))
        .thenReturn(attachment("file-1", 10L, "BOUND", 200L));
    when(conversationMapper.countMember(1L, 200L, 99L)).thenReturn(0);

    assertBusinessError(() -> service.downloadUrl(1L, 99L, "file-1"), 40305);
  }

  @Test
  void rejectsUnknownAttachment() {
    when(attachmentMapper.selectByFileId(1L, "file-1")).thenReturn(null);

    assertBusinessError(() -> service.downloadUrl(1L, 10L, "file-1"), 40409);
    assertBusinessError(() -> service.requirePendingForSend(1L, 10L, "file-1"), 40409);
  }

  @Test
  void resolvesPendingAttachmentForSending() {
    when(attachmentMapper.selectByFileId(1L, "file-1"))
        .thenReturn(attachment("file-1", 10L, "PENDING", null));

    AttachmentDescriptor descriptor = service.requirePendingForSend(1L, 10L, "file-1");

    assertThat(descriptor.fileId()).isEqualTo("file-1");
    assertThat(descriptor.fileName()).isEqualTo("photo.png");
    assertThat(descriptor.fileSize()).isEqualTo(1024L);
    assertThat(descriptor.contentType()).isEqualTo("image/png");
    assertThat(descriptor.checksum()).isEqualTo("sha256-abc");
  }

  @Test
  void rejectsAttachmentOwnedByAnotherMemberAndAlreadyBoundAttachment() {
    when(attachmentMapper.selectByFileId(1L, "file-1"))
        .thenReturn(attachment("file-1", 11L, "PENDING", null));
    assertBusinessError(() -> service.requirePendingForSend(1L, 10L, "file-1"), 40305);

    when(attachmentMapper.selectByFileId(1L, "file-1"))
        .thenReturn(attachment("file-1", 10L, "BOUND", 200L));
    assertBusinessError(() -> service.requirePendingForSend(1L, 10L, "file-1"), 40905);
  }

  private void assertInvalid(UploadCredentialCommand command) {
    assertBusinessError(() -> service.createUploadCredential(1L, 10L, command), 40001);
  }

  private static ImAttachment attachment(
      String fileId, long uploader, String status, Long conversationId) {
    ImAttachment attachment = new ImAttachment();
    attachment.setTenantId(1L);
    attachment.setFileId(fileId);
    attachment.setUploaderMemberId(uploader);
    attachment.setStorageKey("attachments/1/" + fileId);
    attachment.setFileName("photo.png");
    attachment.setFileSize(1024L);
    attachment.setContentType("image/png");
    attachment.setChecksum("sha256-abc");
    attachment.setStatus(status);
    attachment.setConversationId(conversationId);
    return attachment;
  }

  private static void assertBusinessError(Runnable action, int expectedCode) {
    assertThatThrownBy(action::run)
        .isInstanceOf(BusinessException.class)
        .satisfies(
            ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(expectedCode));
  }
}
