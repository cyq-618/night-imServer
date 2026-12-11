package com.nightim.gateway.group;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.group.dto.AddGroupMembersRequest;
import com.nightim.gateway.group.dto.ChangeGroupMemberRoleRequest;
import com.nightim.gateway.group.dto.CreateGroupRequest;
import com.nightim.gateway.im.CoreImClient;
import com.nightim.gateway.im.dto.GroupDetailView;
import com.nightim.gateway.im.dto.GroupSummaryView;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 群组对外接口。tenantId 与操作者 memberId 只取自 access token，权限校验在 Core 完成。 */
@RestController
@RequestMapping("/api/v1/groups")
public class GroupController {

  private final CoreImClient coreImClient;

  /** 创建群组控制器。 */
  public GroupController(CoreImClient coreImClient) {
    this.coreImClient = coreImClient;
  }

  /** 创建群聊，创建者自动成为群主。 */
  @PostMapping
  public ApiResponse<GroupDetailView> create(@Valid @RequestBody CreateGroupRequest request) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        coreImClient.createGroup(
            context.tenantId(), context.memberId(), request.name(), request.memberIds()));
  }

  /** 列出当前成员已加入的群。 */
  @GetMapping
  public ApiResponse<List<GroupSummaryView>> list() {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(coreImClient.listGroups(context.tenantId(), context.memberId()));
  }

  /** 查询群详情；非群成员访问由 Core 拒绝。 */
  @GetMapping("/{groupId}")
  public ApiResponse<GroupDetailView> get(@PathVariable long groupId) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(coreImClient.getGroup(context.tenantId(), context.memberId(), groupId));
  }

  /** 批量加人，仅群主/管理员可操作。 */
  @PostMapping("/{groupId}/members")
  public ApiResponse<GroupDetailView> addMembers(
      @PathVariable long groupId, @Valid @RequestBody AddGroupMembersRequest request) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        coreImClient.addGroupMembers(
            context.tenantId(), context.memberId(), groupId, request.memberIds()));
  }

  /** 移除群成员，权限与目标成员合法性由 Core 校验。 */
  @DeleteMapping("/{groupId}/members/{memberId}")
  public ApiResponse<GroupDetailView> removeMember(
      @PathVariable long groupId, @PathVariable long memberId) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        coreImClient.removeGroupMember(context.tenantId(), context.memberId(), groupId, memberId));
  }

  /** 调整成员群内角色，仅群主可操作。 */
  @PatchMapping("/{groupId}/members/{memberId}/role")
  public ApiResponse<GroupDetailView> changeMemberRole(
      @PathVariable long groupId,
      @PathVariable long memberId,
      @Valid @RequestBody ChangeGroupMemberRoleRequest request) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        coreImClient.changeGroupMemberRole(
            context.tenantId(), context.memberId(), groupId, memberId, request.role()));
  }

  /** 当前成员退出群；群主退群语义由 Core 决定。 */
  @PostMapping("/{groupId}/leave")
  public ApiResponse<Void> leave(@PathVariable long groupId) {
    AuthContext context = AuthContextHolder.require();
    coreImClient.leaveGroup(context.tenantId(), context.memberId(), groupId);
    return ApiResponse.ok(null);
  }

  /** 解散群聊，仅群主可操作。 */
  @DeleteMapping("/{groupId}")
  public ApiResponse<Void> dismiss(@PathVariable long groupId) {
    AuthContext context = AuthContextHolder.require();
    coreImClient.dismissGroup(context.tenantId(), context.memberId(), groupId);
    return ApiResponse.ok(null);
  }
}
