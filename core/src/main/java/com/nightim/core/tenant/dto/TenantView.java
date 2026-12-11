package com.nightim.core.tenant.dto;

public record TenantView(
    /** 租户 ID。 */
    long id,
    /** 租户编码。 */
    String tenantCode,
    /** 租户名称。 */
    String name,
    /** 租户状态。 */
    String status) {}
