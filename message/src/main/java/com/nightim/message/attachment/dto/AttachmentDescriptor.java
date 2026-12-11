package com.nightim.message.attachment.dto;

/** 发送附件消息时从 im_attachment 解析出的元数据。只用于本次事务与事件展开， 不作为客户端可回显的权威内容。 */
public record AttachmentDescriptor(
    /** 附件 ID。 */
    String fileId,
    /** 文件原名。 */
    String fileName,
    /** 文件字节数。 */
    long fileSize,
    /** MIME 类型。 */
    String contentType,
    /** 文件校验和，可空。 */
    String checksum) {}
