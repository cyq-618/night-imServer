package com.nightim.message.message.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** im_message.payload_json 的权威结构。文本消息只序列化 text； 附件消息保存 fileId 等引用（内容在对象存储），不把文件字节写进消息表。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MessagePayload(
    /** 文本正文。 */
    String text,
    /** 附件 ID。 */
    String fileId,
    /** 文件原名。 */
    String fileName,
    /** 文件字节数。 */
    Long fileSize,
    /** MIME 类型。 */
    String contentType,
    /** 文件校验和。 */
    String checksum) {}
