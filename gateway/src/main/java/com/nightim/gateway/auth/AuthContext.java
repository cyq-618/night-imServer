package com.nightim.gateway.auth;

import java.util.List;

/** 通过 access token 解析出的请求身份。tenantId 只能来自 token，不接受请求头传参。 */
public record AuthContext(
    /** 用户 ID。 */
    long userId,
    /** 租户 ID。 */
    long tenantId,
    /** 租户成员 ID。 */
    long memberId,
    /** 设备 ID。 */
    String deviceId,
    /** 角色列表。 */
    List<String> roles) {}
