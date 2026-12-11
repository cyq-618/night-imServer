package com.nightim.message.attachment.dto;

/** 上传凭证：客户端用 uploadUrl 直传对象存储，完成后发送带 fileId 的消息。 Content-Type 参与签名，客户端上传时必须与申请时一致。 */
public record UploadCredentialView(
    /** 附件 ID。 */
    String fileId,
    /** 上传预签名直链。 */
    String uploadUrl,
    /** MIME 类型，上传时必须一致。 */
    String contentType,
    /** 过期时间戳（毫秒）。 */
    long expiresAt) {}
