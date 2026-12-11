package com.nightim.gateway.attachment.dto;

/** 短期下载 URL 与附件元数据；每次申请都会重新校验租户、成员与附件权限。 */
public record DownloadUrlView(
    /** 附件文件 ID。 */
    String fileId,
    /** 文件名。 */
    String fileName,
    /** 文件大小。 */
    long fileSize,
    /** MIME 类型。 */
    String contentType,
    /** 预签名下载 URL。 */
    String downloadUrl,
    /** 过期时间戳。 */
    long expiresAt) {}
