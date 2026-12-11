package com.nightim.message.search.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** ES 中一条消息的派生文档。群副本不单独建文档，一条权威消息只索引一次； 附件消息只索引元数据，不索引文件内容。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MessageSearchDocument(
    /** 消息 UUID。 */
    @JsonProperty("message_uuid") String messageUuid,
    /** 租户 ID。 */
    @JsonProperty("tenant_id") long tenantId,
    /** 会话 ID。 */
    @JsonProperty("conversation_id") long conversationId,
    /** 会话类型。 */
    @JsonProperty("conversation_type") String conversationType,
    /** 会话内 seq。 */
    @JsonProperty("seq") long seq,
    /** 发送者成员 ID。 */
    @JsonProperty("sender_member_id") long senderMemberId,
    /** 消息类型。 */
    @JsonProperty("msg_type") String msgType,
    /** 文本正文。 */
    @JsonProperty("text") String text,
    /** 附件文件名。 */
    @JsonProperty("file_name") String fileName,
    /** 附件字节数。 */
    @JsonProperty("file_size") Long fileSize,
    /** 附件 MIME 类型。 */
    @JsonProperty("content_type") String contentType,
    /** 创建时间戳（毫秒）。 */
    @JsonProperty("created_at") long createdAt,
    /** 是否已撤回。 */
    @JsonProperty("recalled") boolean recalled,
    /** 撤回时间戳（毫秒）。 */
    @JsonProperty("recalled_at") Long recalledAt) {}
