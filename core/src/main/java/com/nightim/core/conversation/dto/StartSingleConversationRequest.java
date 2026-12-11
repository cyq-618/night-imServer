package com.nightim.core.conversation.dto;

public record StartSingleConversationRequest(
    /** 单聊对端成员 ID。 */
    Long peerMemberId) {}
