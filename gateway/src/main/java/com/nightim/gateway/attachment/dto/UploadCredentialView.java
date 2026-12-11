package com.nightim.gateway.attachment.dto;

/** 上传凭证：客户端用 uploadUrl 直传对象存储，完成后发送带 fileId 的消息。 */
public record UploadCredentialView(
    /** 附件文件 ID。 */
    String fileId,
    /** 预签名上传 URL。 */
    String uploadUrl,
    /** MIME 类型。 */
    String contentType,
    /** 过期时间戳。 */
    long expiresAt) {}
