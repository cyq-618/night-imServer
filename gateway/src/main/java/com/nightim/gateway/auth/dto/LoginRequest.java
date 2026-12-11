package com.nightim.gateway.auth.dto;

import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
    /** 用户名。 */
    @NotBlank String username,
    /** 密码。 */
    @NotBlank String password,
    /** 设备 ID。 */
    @NotBlank String deviceId,
    /** 设备平台。 */
    @NotBlank String platform) {}
