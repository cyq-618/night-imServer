package com.nightim.connect.auth;

import java.util.List;

/** 首帧 AUTH 验签后绑定的连接身份。tenant/member/device 只来自 token claims。 */
public record ConnectionIdentity(
    /** 用户 ID。 */
    long userId,
    /** 租户 ID。 */
    long tenantId,
    /** 成员 ID。 */
    long memberId,
    /** 设备 ID。 */
    String deviceId,
    /** 角色列表。 */
    List<String> roles) {}
