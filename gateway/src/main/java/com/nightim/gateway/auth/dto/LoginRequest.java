package com.nightim.gateway.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record LoginRequest(
    /** 用户名。 */
    @NotBlank String username,
    /** 密码。 */
    @NotBlank String password,
    /** 设备 ID。 */
    @NotBlank @Size(max = 64) String deviceId,
    /** 设备平台。 */
    @NotBlank @Size(max = 32) String platform) {}
