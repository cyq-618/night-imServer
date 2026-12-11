package com.nightim.message.attachment.dto;

/** 下载 URL 与附件元数据。URL 短期有效，权限在每次申请时重新校验。 */
public record DownloadUrlView(
    /** 附件 ID。 */
    String fileId,
    /** 文件原名。 */
    String fileName,
    /** 文件字节数。 */
    long fileSize,
    /** MIME 类型。 */
    String contentType,
    /** 下载预签名直链。 */
    String downloadUrl,
    /** 过期时间戳（毫秒）。 */
    long expiresAt) {}
