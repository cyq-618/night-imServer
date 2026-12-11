package com.nightim.gateway.attachment;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.attachment.dto.DownloadUrlView;
import com.nightim.gateway.attachment.dto.UploadCredentialRequest;
import com.nightim.gateway.attachment.dto.UploadCredentialView;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 附件对外接口。身份只取 access token 解析结果；权限与对象存储签名由 Message 负责， 文件内容不经过 Gateway，也不经过任何 IM 服务。 */
@RestController
@RequestMapping("/api/v1/attachments")
public class AttachmentController {

  private final AttachmentClient attachmentClient;

  /** 创建附件控制器。 */
  public AttachmentController(AttachmentClient attachmentClient) {
    this.attachmentClient = attachmentClient;
  }

  /** 申请直传凭证，返回预签名 PUT URL 与 fileId；文件内容不经 Gateway 传输。 */
  @PostMapping("/upload-credentials")
  public ApiResponse<UploadCredentialView> createUploadCredential(
      @RequestBody UploadCredentialRequest request) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        attachmentClient.createUploadCredential(context.tenantId(), context.memberId(), request));
  }

  /** 获取附件下载预签名 URL；上传者始终可下载，绑定后会话成员可下载。 */
  @GetMapping("/{fileId}/download-url")
  public ApiResponse<DownloadUrlView> downloadUrl(@PathVariable String fileId) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        attachmentClient.downloadUrl(context.tenantId(), context.memberId(), fileId));
  }
}
