package com.nightim.message.attachment.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.message.attachment.dto.DownloadUrlView;
import com.nightim.message.attachment.dto.UploadCredentialCommand;
import com.nightim.message.attachment.dto.UploadCredentialView;
import com.nightim.message.attachment.service.AttachmentService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 附件内部接口。tenantId 与 actor memberId 由 Gateway 从 access token 注入， Message 不信任客户端自报身份；文件内容不经过本服务。 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}/attachments")
public class InternalAttachmentController {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final AttachmentService attachmentService;

  /** 创建附件内部接口控制器。 */
  public InternalAttachmentController(AttachmentService attachmentService) {
    this.attachmentService = attachmentService;
  }

  /** 签发上传凭证：服务端生成 fileId 与预签名 PUT URL，附件记录初始为 PENDING。 */
  @PostMapping("/upload-credentials")
  public ApiResponse<UploadCredentialView> createUploadCredential(
      @PathVariable long tenantId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId,
      @RequestBody UploadCredentialCommand command) {
    return ApiResponse.ok(
        attachmentService.createUploadCredential(tenantId, actorMemberId, command));
  }

  /** 返回短期下载 URL；仅上传者本人或已绑定会话的成员可获取。 */
  @GetMapping("/{fileId}/download-url")
  public ApiResponse<DownloadUrlView> downloadUrl(
      @PathVariable long tenantId,
      @PathVariable String fileId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    return ApiResponse.ok(attachmentService.downloadUrl(tenantId, actorMemberId, fileId));
  }
}
