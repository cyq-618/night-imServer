package com.nightim.gateway.attachment.dto;

/** 申请上传凭证的对外入参。fileId 与 storageKey 由服务端生成，客户端不能指定对象 Key。 */
public record UploadCredentialRequest(
    /** 文件名。 */
    String fileName,
    /** 文件大小。 */
    Long fileSize,
    /** MIME 类型。 */
    String contentType,
    /** 文件校验和。 */
    String checksum) {}
