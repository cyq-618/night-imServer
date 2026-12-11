package com.nightim.message.message.dto;

import com.nightim.message.message.entity.ImMessage;

/** 消息持久化结果：权威正文，以及发送事务内已锁定的会话类型。 conversationType 供提交后展开接收成员使用，避免异步阶段再查一次会话表。 */
public record PersistedMessage(ImMessage message, String conversationType) {}
