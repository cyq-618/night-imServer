package com.nightim.core.group.service;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.core.conversation.entity.ImConversation;
import com.nightim.core.conversation.mapper.ImConversationMapper;
import com.nightim.core.conversation.mapper.ImConversationMemberMapper;
import com.nightim.core.error.CoreErrorCode;
import com.nightim.core.group.cache.GroupMemberCacheEvictor;
import com.nightim.core.group.dto.GroupDetailView;
import com.nightim.core.group.dto.GroupMemberView;
import com.nightim.core.group.dto.GroupSummaryView;
import com.nightim.core.group.entity.ImGroup;
import com.nightim.core.group.mapper.ImGroupMapper;
import com.nightim.core.group.mapper.ImGroupMemberMapper;
import com.nightim.core.member.entity.TenantMember;
import com.nightim.core.member.mapper.TenantMemberMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GroupService {

  private static final Logger log = LoggerFactory.getLogger(GroupService.class);

  private static final int MAX_GROUP_MEMBERS = 1000;
  private static final int GROUP_NAME_MAX_LENGTH = 128;
  private static final Set<String> MANAGE_ROLES = Set.of("OWNER", "ADMIN");
  private static final Set<String> ALL_ROLES = Set.of("OWNER", "ADMIN", "MEMBER");
  private static final Set<String> ASSIGNABLE_ROLES = Set.of("ADMIN", "MEMBER");

  private final ImGroupMapper groupMapper;
  private final ImGroupMemberMapper groupMemberMapper;
  private final ImConversationMapper conversationMapper;
  private final ImConversationMemberMapper conversationMemberMapper;
  private final TenantMemberMapper tenantMemberMapper;
  private final GroupMemberCacheEvictor cacheEvictor;

  /** 创建群组服务。 */
  public GroupService(
      ImGroupMapper groupMapper,
      ImGroupMemberMapper groupMemberMapper,
      ImConversationMapper conversationMapper,
      ImConversationMemberMapper conversationMemberMapper,
      TenantMemberMapper tenantMemberMapper,
      GroupMemberCacheEvictor cacheEvictor) {
    this.groupMapper = groupMapper;
    this.groupMemberMapper = groupMemberMapper;
    this.conversationMapper = conversationMapper;
    this.conversationMemberMapper = conversationMemberMapper;
    this.tenantMemberMapper = tenantMemberMapper;
    this.cacheEvictor = cacheEvictor;
  }

  /** 建群同时创建对应的群会话。创建者固定为群主；被邀请人必须是同租户 ACTIVE 成员。 */
  @Transactional("coreTransactionManager")
  public GroupDetailView create(
      long tenantId, long actorMemberId, String name, List<Long> memberIds) {
    requireActiveTenantMember(tenantId, actorMemberId);
    String normalizedName = normalizeGroupName(name);
    List<Long> inviteeIds = normalizeMemberIds(memberIds, actorMemberId);
    requireActiveTenantMembers(tenantId, inviteeIds);
    if (inviteeIds.size() + 1 > MAX_GROUP_MEMBERS) {
      throw new BusinessException(CoreErrorCode.GROUP_MEMBER_LIMIT_EXCEEDED);
    }

    ImGroup group = new ImGroup();
    group.setTenantId(tenantId);
    group.setName(normalizedName);
    group.setOwnerMemberId(actorMemberId);
    group.setStatus("ACTIVE");
    groupMapper.insert(group);

    groupMemberMapper.upsertActiveMembers(tenantId, group.getId(), List.of(actorMemberId), "OWNER");
    if (!inviteeIds.isEmpty()) {
      groupMemberMapper.upsertActiveMembers(tenantId, group.getId(), inviteeIds, "MEMBER");
    }

    ImConversation conversation = new ImConversation();
    conversation.setTenantId(tenantId);
    conversation.setConversationType("GROUP");
    conversation.setGroupId(group.getId());
    conversation.setLastSeq(0L);
    conversation.setStatus("ACTIVE");
    conversationMapper.insert(conversation);

    List<Long> allMemberIds = new ArrayList<>(inviteeIds.size() + 1);
    allMemberIds.add(actorMemberId);
    allMemberIds.addAll(inviteeIds);
    conversationMemberMapper.insertIgnoreMembers(tenantId, conversation.getId(), allMemberIds);

    log.info(
        "Group created: tenantId={}, groupId={}, conversationId={}, memberCount={}, operatorMemberId={}",
        tenantId,
        group.getId(),
        conversation.getId(),
        allMemberIds.size(),
        actorMemberId);
    return loadDetail(tenantId, group, actorMemberId);
  }

  /** 列出我加入的 ACTIVE 群，含我的角色与会话 ID；非本租户活跃成员直接拒绝。 */
  public List<GroupSummaryView> list(long tenantId, long actorMemberId) {
    requireActiveTenantMember(tenantId, actorMemberId);
    return groupMapper.selectActiveByMember(tenantId, actorMemberId).stream()
        .map(
            row ->
                new GroupSummaryView(
                    row.getGroupId(),
                    row.getName(),
                    row.getOwnerMemberId(),
                    row.getMyRole(),
                    row.getConversationId(),
                    row.getMemberCount() == null ? 0 : row.getMemberCount(),
                    row.getCreatedAt()))
        .toList();
  }

  /** 查询群详情与成员列表；非群成员返回 403，群不存在或已解散返回 404。 */
  public GroupDetailView get(long tenantId, long actorMemberId, long groupId) {
    requireActiveTenantMember(tenantId, actorMemberId);
    ImGroup group = groupMapper.selectActiveByTenantAndId(tenantId, groupId);
    if (group == null) {
      throw new BusinessException(CoreErrorCode.GROUP_NOT_FOUND);
    }
    requireGroupRole(tenantId, groupId, actorMemberId, ALL_ROLES);
    return loadDetail(tenantId, group, actorMemberId);
  }

  /** 加人只允许群主/管理员。锁群行后再算容量，避免并发邀请突破 1000 人上限。 */
  @Transactional("coreTransactionManager")
  public GroupDetailView addMembers(
      long tenantId, long actorMemberId, long groupId, List<Long> memberIds) {
    ImGroup group = lockActiveGroup(tenantId, groupId);
    requireActiveTenantMember(tenantId, actorMemberId);
    requireGroupRole(tenantId, groupId, actorMemberId, MANAGE_ROLES);
    if (memberIds == null || memberIds.isEmpty()) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    List<Long> requestedIds = normalizeMemberIds(memberIds, null);
    requireActiveTenantMembers(tenantId, requestedIds);

    Set<Long> currentMemberIds =
        new HashSet<>(groupMemberMapper.selectActiveMemberIds(tenantId, groupId));
    long newMemberCount =
        requestedIds.stream().filter(id -> !currentMemberIds.contains(id)).count();
    if (currentMemberIds.size() + newMemberCount > MAX_GROUP_MEMBERS) {
      throw new BusinessException(CoreErrorCode.GROUP_MEMBER_LIMIT_EXCEEDED);
    }

    groupMemberMapper.upsertActiveMembers(tenantId, groupId, requestedIds, "MEMBER");
    ImConversation conversation = requireGroupConversation(tenantId, groupId);
    conversationMemberMapper.insertIgnoreMembers(tenantId, conversation.getId(), requestedIds);
    cacheEvictor.evictAfterCommit(tenantId, conversation.getId());

    log.info(
        "Group members added: tenantId={}, groupId={}, addedCount={}, operatorMemberId={}",
        tenantId,
        groupId,
        requestedIds.size(),
        actorMemberId);
    return loadDetail(tenantId, group, actorMemberId);
  }

  /** 踢人：群主可移除管理员/成员，管理员只能移除普通成员，群主本人不可被移除。 */
  @Transactional("coreTransactionManager")
  public GroupDetailView removeMember(
      long tenantId, long actorMemberId, long groupId, long targetMemberId) {
    ImGroup group = lockActiveGroup(tenantId, groupId);
    requireActiveTenantMember(tenantId, actorMemberId);
    String actorRole = requireGroupRole(tenantId, groupId, actorMemberId, MANAGE_ROLES);
    String targetRole = groupMemberMapper.selectActiveRole(tenantId, groupId, targetMemberId);
    if (targetRole == null) {
      throw new BusinessException(CoreErrorCode.GROUP_MEMBER_NOT_FOUND);
    }
    if ("OWNER".equals(targetRole)) {
      throw new BusinessException(CoreErrorCode.GROUP_OWNER_RESTRICTED);
    }
    if ("ADMIN".equals(targetRole) && !"OWNER".equals(actorRole)) {
      throw new BusinessException(CommonErrorCode.FORBIDDEN);
    }

    groupMemberMapper.markLeftIfActive(tenantId, groupId, targetMemberId);
    ImConversation conversation = requireGroupConversation(tenantId, groupId);
    conversationMemberMapper.deleteMember(tenantId, conversation.getId(), targetMemberId);
    cacheEvictor.evictAfterCommit(tenantId, conversation.getId());

    log.info(
        "Group member removed: tenantId={}, groupId={}, memberId={}, operatorMemberId={}",
        tenantId,
        groupId,
        targetMemberId,
        actorMemberId);
    return loadDetail(tenantId, group, actorMemberId);
  }

  /** 主动退群。群主必须先解散群（本阶段不提供群主转让），避免出现无人群。 */
  @Transactional("coreTransactionManager")
  public void leave(long tenantId, long actorMemberId, long groupId) {
    lockActiveGroup(tenantId, groupId);
    requireActiveTenantMember(tenantId, actorMemberId);
    String role = groupMemberMapper.selectActiveRole(tenantId, groupId, actorMemberId);
    if (role == null) {
      throw new BusinessException(CommonErrorCode.FORBIDDEN);
    }
    if ("OWNER".equals(role)) {
      throw new BusinessException(CoreErrorCode.GROUP_OWNER_RESTRICTED);
    }

    groupMemberMapper.markLeftIfActive(tenantId, groupId, actorMemberId);
    ImConversation conversation = requireGroupConversation(tenantId, groupId);
    conversationMemberMapper.deleteMember(tenantId, conversation.getId(), actorMemberId);
    cacheEvictor.evictAfterCommit(tenantId, conversation.getId());

    log.info(
        "Group member left: tenantId={}, groupId={}, memberId={}",
        tenantId,
        groupId,
        actorMemberId);
  }

  /** 解散群：群会话同步置为 DISMISSED，成员关系保留用于审计，但不再出现在列表和详情中。 */
  @Transactional("coreTransactionManager")
  public void dismiss(long tenantId, long actorMemberId, long groupId) {
    lockActiveGroup(tenantId, groupId);
    requireActiveTenantMember(tenantId, actorMemberId);
    String role = groupMemberMapper.selectActiveRole(tenantId, groupId, actorMemberId);
    if (!"OWNER".equals(role)) {
      throw new BusinessException(CommonErrorCode.FORBIDDEN);
    }

    groupMapper.updateStatusIfCurrent(tenantId, groupId, "ACTIVE", "DISMISSED");
    ImConversation conversation = conversationMapper.selectByGroupId(tenantId, groupId);
    if (conversation != null) {
      conversationMapper.updateStatusIfCurrent(
          tenantId, conversation.getId(), "ACTIVE", "DISMISSED");
      cacheEvictor.evictAfterCommit(tenantId, conversation.getId());
    }

    log.info(
        "Group dismissed: tenantId={}, groupId={}, operatorMemberId={}",
        tenantId,
        groupId,
        actorMemberId);
  }

  /** 群主设置/取消管理员。OWNER 角色不可通过该接口授予或转移。 */
  @Transactional("coreTransactionManager")
  public GroupDetailView changeMemberRole(
      long tenantId, long actorMemberId, long groupId, long targetMemberId, String role) {
    String targetRole = normalizeAssignableRole(role);
    ImGroup group = lockActiveGroup(tenantId, groupId);
    requireActiveTenantMember(tenantId, actorMemberId);
    requireGroupRole(tenantId, groupId, actorMemberId, Set.of("OWNER"));

    String currentRole = groupMemberMapper.selectActiveRole(tenantId, groupId, targetMemberId);
    if (currentRole == null) {
      throw new BusinessException(CoreErrorCode.GROUP_MEMBER_NOT_FOUND);
    }
    if ("OWNER".equals(currentRole)) {
      throw new BusinessException(CoreErrorCode.GROUP_OWNER_RESTRICTED);
    }
    if (!targetRole.equals(currentRole)) {
      groupMemberMapper.updateRoleIfActive(tenantId, groupId, targetMemberId, targetRole);
      log.info(
          "Group member role changed: tenantId={}, groupId={}, memberId={}, role={}->{}, operatorMemberId={}",
          tenantId,
          groupId,
          targetMemberId,
          currentRole,
          targetRole,
          actorMemberId);
    }
    return loadDetail(tenantId, group, actorMemberId);
  }

  /** 组装群详情；查看者已不在群内时拒绝，会话缺失按内部错误处理。 */
  private GroupDetailView loadDetail(long tenantId, ImGroup group, long viewerMemberId) {
    String viewerRole = groupMemberMapper.selectActiveRole(tenantId, group.getId(), viewerMemberId);
    if (viewerRole == null) {
      throw new BusinessException(CommonErrorCode.FORBIDDEN);
    }
    ImConversation conversation = requireGroupConversation(tenantId, group.getId());
    List<GroupMemberView> members =
        groupMemberMapper.selectActiveMembers(tenantId, group.getId()).stream()
            .map(
                row ->
                    new GroupMemberView(
                        row.getMemberId(),
                        row.getDisplayName(),
                        row.getAvatarUrl(),
                        row.getMemberNo(),
                        row.getRoleCode(),
                        row.getJoinedAt()))
            .toList();
    return new GroupDetailView(
        group.getId(),
        group.getName(),
        group.getOwnerMemberId(),
        viewerRole,
        conversation.getId(),
        group.getCreatedAt(),
        members);
  }

  /** 以行锁读取 ACTIVE 群，串行化并发成员变更；群不存在或已解散抛 404。 */
  private ImGroup lockActiveGroup(long tenantId, long groupId) {
    ImGroup group = groupMapper.selectActiveByTenantAndIdForUpdate(tenantId, groupId);
    if (group == null) {
      throw new BusinessException(CoreErrorCode.GROUP_NOT_FOUND);
    }
    return group;
  }

  /** 取群对应会话；缺失说明群与会话不一致，对外只报内部错误。 */
  private ImConversation requireGroupConversation(long tenantId, long groupId) {
    ImConversation conversation = conversationMapper.selectByGroupId(tenantId, groupId);
    if (conversation == null) {
      // 群及其会话在同一事务创建，缺失属于数据不一致，不向客户端暴露内部细节。
      throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
    }
    return conversation;
  }

  /** 校验成员属于本租户且为 ACTIVE，否则按无权限拒绝。 */
  private void requireActiveTenantMember(long tenantId, long memberId) {
    TenantMember member = tenantMemberMapper.selectByTenantAndId(tenantId, memberId);
    if (member == null || !"ACTIVE".equals(member.getStatus())) {
      throw new BusinessException(CommonErrorCode.FORBIDDEN);
    }
  }

  /** 批量校验成员均为本租户 ACTIVE，存在缺失即抛成员不存在。 */
  private void requireActiveTenantMembers(long tenantId, List<Long> memberIds) {
    if (memberIds.isEmpty()) {
      return;
    }
    List<TenantMember> members = tenantMemberMapper.selectActiveByTenantAndIds(tenantId, memberIds);
    if (members.size() != memberIds.size()) {
      throw new BusinessException(CoreErrorCode.MEMBER_NOT_FOUND);
    }
  }

  /** 校验成员群角色在允许集合内，返回实际角色；不满足按无权限拒绝。 */
  private String requireGroupRole(
      long tenantId, long groupId, long memberId, Set<String> allowedRoles) {
    String role = groupMemberMapper.selectActiveRole(tenantId, groupId, memberId);
    if (role == null || !allowedRoles.contains(role)) {
      throw new BusinessException(CommonErrorCode.FORBIDDEN);
    }
    return role;
  }

  /** 校验并归一化群名称：去除空白，空串或超长按参数错误拒绝。 */
  private static String normalizeGroupName(String name) {
    if (name == null) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    String trimmed = name.trim();
    if (trimmed.isEmpty() || trimmed.length() > GROUP_NAME_MAX_LENGTH) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return trimmed;
  }

  /** 校验成员 ID 并去重保序，可选排除指定成员，非法 ID 抛参数错误。 */
  private static List<Long> normalizeMemberIds(List<Long> memberIds, Long excludedMemberId) {
    if (memberIds == null || memberIds.isEmpty()) {
      return List.of();
    }
    LinkedHashSet<Long> distinctIds = new LinkedHashSet<>();
    for (Long memberId : memberIds) {
      if (memberId == null || memberId <= 0) {
        throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
      }
      if (excludedMemberId == null || !excludedMemberId.equals(memberId)) {
        distinctIds.add(memberId);
      }
    }
    return List.copyOf(distinctIds);
  }

  /** 归一化可授予角色：仅接受 ADMIN/MEMBER，其余按参数错误拒绝。 */
  private static String normalizeAssignableRole(String role) {
    if (role == null) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    String normalized = role.trim().toUpperCase(Locale.ROOT);
    if (!ASSIGNABLE_ROLES.contains(normalized)) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return normalized;
  }
}
