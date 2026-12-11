package com.nightim.message.attachment.dto;

/** 申请上传凭证的入参。client 不传 fileId / storageKey，全部由服务端生成， 避免客户端指定任意对象 Key。 */
public record UploadCredentialCommand(
    /** 文件原名。 */
    String fileName,
    /** 文件字节数。 */
    Long fileSize,
    /** MIME 类型。 */
    String contentType,
    /** 文件校验和，可空。 */
    String checksum) {}
