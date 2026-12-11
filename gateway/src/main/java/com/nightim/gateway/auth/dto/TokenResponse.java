package com.nightim.gateway.auth.dto;

import java.util.List;

/** 登录/选择租户/刷新的统一响应。按状态二选一：已认证返回 token，需选择租户返回 selectionToken 与候选列表。 */
public record TokenResponse(
    /** 响应状态。 */
    String status,
    /** 访问令牌。 */
    String accessToken,
    /** 刷新令牌。 */
    String refreshToken,
    /** 访问令牌有效秒数。 */
    Long expiresIn,
    /** 租户选择凭证。 */
    String selectionToken,
    /** 选择凭证有效秒数。 */
    Long selectionExpiresIn,
    /** 已选租户摘要。 */
    TenantSummary tenant,
    /** 可选租户列表。 */
    List<TenantSummary> tenants) {

  public static final String AUTHENTICATED = "AUTHENTICATED";
  public static final String TENANT_SELECTION_REQUIRED = "TENANT_SELECTION_REQUIRED";

  /** 构造已认证的响应。 */
  public static TokenResponse authenticated(
      String accessToken, String refreshToken, long expiresIn, TenantSummary tenant) {
    return new TokenResponse(
        AUTHENTICATED, accessToken, refreshToken, expiresIn, null, null, tenant, null);
  }

  /** 构造需选择租户的响应。 */
  public static TokenResponse selectionRequired(
      String selectionToken, long expiresIn, List<TenantSummary> tenants) {
    return new TokenResponse(
        TENANT_SELECTION_REQUIRED, null, null, null, selectionToken, expiresIn, null, tenants);
  }
}
