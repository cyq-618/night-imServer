package com.nightim.message.message.dto;

import com.nightim.message.message.entity.ImMessage;

/** 消息持久化结果：权威正文、发送事务内已锁定的会话类型，以及解析后的正文对象。 payload 随结果透传，供提交后展开成员时直接复用，避免从 payload_json 再反序列化一次。 */
public record PersistedMessage(
    ImMessage message, String conversationType, MessagePayload payload) {}
