package com.nightim.gateway.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SelectTenantRequest(
    /** 租户选择凭证。 */
    @NotBlank String selectionToken,
    /** 目标租户 ID。 */
    @NotNull Long tenantId,
    /** 设备 ID。 */
    @NotBlank @Size(max = 64) String deviceId,
    /** 设备平台。 */
    @NotBlank @Size(max = 32) String platform) {}
