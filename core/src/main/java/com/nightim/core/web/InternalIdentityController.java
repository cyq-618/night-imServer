package com.nightim.core.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.core.member.dto.MembershipView;
import com.nightim.core.member.service.TenantMemberService;
import com.nightim.core.tenant.dto.TenantView;
import com.nightim.core.tenant.service.TenantService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 内部身份查询接口，供 Gateway 登录链路使用。 第一阶段仅部署在内网，未加服务间鉴权，禁止直接暴露公网。 */
@RestController
@RequestMapping("/internal/v1")
public class InternalIdentityController {

  private final TenantService tenantService;
  private final TenantMemberService tenantMemberService;

  /** 创建身份内部接口控制器。 */
  public InternalIdentityController(
      TenantService tenantService, TenantMemberService tenantMemberService) {
    this.tenantService = tenantService;
    this.tenantMemberService = tenantMemberService;
  }

  /** 查询租户基本信息，供登录链路使用。 */
  @GetMapping("/tenants/{tenantId}")
  public ApiResponse<TenantView> getTenant(@PathVariable long tenantId) {
    return ApiResponse.ok(tenantService.getTenant(tenantId));
  }

  /** 列出账号可登录的租户，过滤停用/离职成员与停用租户。 */
  @GetMapping("/users/{userId}/memberships")
  public ApiResponse<List<MembershipView>> listMemberships(@PathVariable long userId) {
    return ApiResponse.ok(tenantMemberService.listActiveMemberships(userId));
  }
}
