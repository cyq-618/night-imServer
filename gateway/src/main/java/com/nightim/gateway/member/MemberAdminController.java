package com.nightim.gateway.member;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.member.dto.ChangeMemberStatusRequest;
import com.nightim.gateway.member.dto.MemberStatusView;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理员操作接口。租户与操作者身份只取自 access token，成员 ID 必须属于同一租户。 */
@RestController
@RequestMapping("/api/v1/admin/members")
public class MemberAdminController {

  private final MemberAdminService memberAdminService;

  /** 创建成员管理控制器。 */
  public MemberAdminController(MemberAdminService memberAdminService) {
    this.memberAdminService = memberAdminService;
  }

  /** 修改本租户成员状态；需操作者是群主/管理员，且不能禁用自己。 */
  @PatchMapping("/{memberId}/status")
  public ApiResponse<MemberStatusView> changeStatus(
      @PathVariable long memberId, @Valid @RequestBody ChangeMemberStatusRequest request) {
    return ApiResponse.ok(
        memberAdminService.changeStatus(AuthContextHolder.require(), memberId, request.status()));
  }
}
