package com.nightim.core.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.core.member.dto.ChangeMemberStatusRequest;
import com.nightim.core.member.dto.MemberStatusView;
import com.nightim.core.member.service.TenantMemberService;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 成员管理内部接口，供 Gateway 管理员操作转发。tenantId 与操作者身份由 Gateway 从 access token 解析。 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}/members")
public class InternalMemberController {

  private final TenantMemberService tenantMemberService;

  /** 创建成员管理内部接口控制器。 */
  public InternalMemberController(TenantMemberService tenantMemberService) {
    this.tenantMemberService = tenantMemberService;
  }

  /** 变更成员状态，按状态机校验合法迁移。 */
  @PatchMapping("/{memberId}/status")
  public ApiResponse<MemberStatusView> changeStatus(
      @PathVariable long tenantId,
      @PathVariable long memberId,
      @RequestBody ChangeMemberStatusRequest request) {
    return ApiResponse.ok(tenantMemberService.changeStatus(tenantId, memberId, request.status()));
  }
}
