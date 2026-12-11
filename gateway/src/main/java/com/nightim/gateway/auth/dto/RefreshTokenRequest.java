package com.nightim.gateway.auth.dto;

import jakarta.validation.constraints.NotBlank;

public record RefreshTokenRequest(
    /** 刷新令牌。 */
    @NotBlank String refreshToken) {}
