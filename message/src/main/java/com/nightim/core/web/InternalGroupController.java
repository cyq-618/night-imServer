package com.nightim.core.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.core.group.dto.AddGroupMembersRequest;
import com.nightim.core.group.dto.ChangeGroupMemberRoleRequest;
import com.nightim.core.group.dto.CreateGroupRequest;
import com.nightim.core.group.dto.GroupDetailView;
import com.nightim.core.group.dto.GroupSummaryView;
import com.nightim.core.group.service.GroupService;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 群组内部接口，供 Gateway 转发客户端请求。 tenantId 来自 access token；操作者 memberId 由 Gateway 写入
 * X-Actor-Member-Id，Core 再按群成员角色校验权限。
 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}/groups")
public class InternalGroupController {

  private static final String ACTOR_MEMBER_ID_HEADER = "X-Actor-Member-Id";

  private final GroupService groupService;

  /** 创建群组内部接口控制器。 */
  public InternalGroupController(GroupService groupService) {
    this.groupService = groupService;
  }

  /** 建群并同步创建群会话。 */
  @PostMapping
  public ApiResponse<GroupDetailView> create(
      @PathVariable long tenantId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId,
      @RequestBody CreateGroupRequest request) {
    return ApiResponse.ok(
        groupService.create(tenantId, actorMemberId, request.name(), request.memberIds()));
  }

  /** 列出我加入的群。 */
  @GetMapping
  public ApiResponse<List<GroupSummaryView>> list(
      @PathVariable long tenantId, @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    return ApiResponse.ok(groupService.list(tenantId, actorMemberId));
  }

  /** 查询群详情与成员列表。 */
  @GetMapping("/{groupId}")
  public ApiResponse<GroupDetailView> get(
      @PathVariable long tenantId,
      @PathVariable long groupId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    return ApiResponse.ok(groupService.get(tenantId, actorMemberId, groupId));
  }

  /** 邀请成员入群，仅群主/管理员可操作。 */
  @PostMapping("/{groupId}/members")
  public ApiResponse<GroupDetailView> addMembers(
      @PathVariable long tenantId,
      @PathVariable long groupId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId,
      @RequestBody AddGroupMembersRequest request) {
    return ApiResponse.ok(
        groupService.addMembers(tenantId, actorMemberId, groupId, request.memberIds()));
  }

  /** 移除群成员，按操作者与目标角色校验权限。 */
  @DeleteMapping("/{groupId}/members/{memberId}")
  public ApiResponse<GroupDetailView> removeMember(
      @PathVariable long tenantId,
      @PathVariable long groupId,
      @PathVariable long memberId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    return ApiResponse.ok(groupService.removeMember(tenantId, actorMemberId, groupId, memberId));
  }

  /** 群主设置/取消管理员角色。 */
  @PatchMapping("/{groupId}/members/{memberId}/role")
  public ApiResponse<GroupDetailView> changeMemberRole(
      @PathVariable long tenantId,
      @PathVariable long groupId,
      @PathVariable long memberId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId,
      @RequestBody ChangeGroupMemberRoleRequest request) {
    return ApiResponse.ok(
        groupService.changeMemberRole(tenantId, actorMemberId, groupId, memberId, request.role()));
  }

  /** 主动退群，群主必须先解散群。 */
  @PostMapping("/{groupId}/leave")
  public ApiResponse<Void> leave(
      @PathVariable long tenantId,
      @PathVariable long groupId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    groupService.leave(tenantId, actorMemberId, groupId);
    return ApiResponse.ok(null);
  }

  /** 解散群，仅群主可操作，群会话同步置为 DISMISSED。 */
  @DeleteMapping("/{groupId}")
  public ApiResponse<Void> dismiss(
      @PathVariable long tenantId,
      @PathVariable long groupId,
      @RequestHeader(ACTOR_MEMBER_ID_HEADER) long actorMemberId) {
    groupService.dismiss(tenantId, actorMemberId, groupId);
    return ApiResponse.ok(null);
  }
}
