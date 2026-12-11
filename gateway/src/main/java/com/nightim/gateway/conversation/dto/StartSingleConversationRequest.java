package com.nightim.gateway.conversation.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record StartSingleConversationRequest(
    /** 对端成员 ID。 */
    @NotNull @Positive Long peerMemberId) {}
