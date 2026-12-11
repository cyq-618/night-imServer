package com.nightim.core.group.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.core.conversation.entity.ImConversation;
import com.nightim.core.conversation.mapper.ImConversationMapper;
import com.nightim.core.conversation.mapper.ImConversationMemberMapper;
import com.nightim.core.group.cache.GroupMemberCacheEvictor;
import com.nightim.core.group.dto.GroupDetailView;
import com.nightim.core.group.entity.ImGroup;
import com.nightim.core.group.mapper.ImGroupMapper;
import com.nightim.core.group.mapper.ImGroupMemberMapper;
import com.nightim.core.group.mapper.row.GroupMemberRow;
import com.nightim.core.member.entity.TenantMember;
import com.nightim.core.member.mapper.TenantMemberMapper;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class GroupServiceTest {

  private final ImGroupMapper groupMapper = mock(ImGroupMapper.class);
  private final ImGroupMemberMapper groupMemberMapper = mock(ImGroupMemberMapper.class);
  private final ImConversationMapper conversationMapper = mock(ImConversationMapper.class);
  private final ImConversationMemberMapper conversationMemberMapper =
      mock(ImConversationMemberMapper.class);
  private final TenantMemberMapper tenantMemberMapper = mock(TenantMemberMapper.class);
  private final GroupMemberCacheEvictor cacheEvictor = mock(GroupMemberCacheEvictor.class);
  private final GroupService service =
      new GroupService(
          groupMapper,
          groupMemberMapper,
          conversationMapper,
          conversationMemberMapper,
          tenantMemberMapper,
          cacheEvictor);

  @Test
  void createsGroupWithOwnerInviteesAndGroupConversation() {
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(tenantMemberMapper.selectActiveByTenantAndIds(1L, List.of(20L, 30L)))
        .thenReturn(List.of(member(20L, "ACTIVE"), member(30L, "ACTIVE")));
    when(groupMapper.insert(any(ImGroup.class)))
        .thenAnswer(
            invocation -> {
              ImGroup group = invocation.getArgument(0);
              group.setId(100L);
              return 1;
            });
    when(conversationMapper.insert(any(ImConversation.class)))
        .thenAnswer(
            invocation -> {
              ImConversation conversation = invocation.getArgument(0);
              conversation.setId(200L);
              return 1;
            });
    when(conversationMapper.selectByGroupId(1L, 100L)).thenReturn(groupConversation(200L, 100L));
    when(groupMemberMapper.selectActiveRole(1L, 100L, 10L)).thenReturn("OWNER");
    when(groupMemberMapper.selectActiveMembers(1L, 100L))
        .thenReturn(
            List.of(
                groupMemberRow(10L, "Alice", "OWNER"),
                groupMemberRow(20L, "Bob", "MEMBER"),
                groupMemberRow(30L, "Carol", "MEMBER")));

    GroupDetailView view = service.create(1L, 10L, " 项目群 ", List.of(20L, 30L, 20L));

    assertThat(view.groupId()).isEqualTo(100L);
    assertThat(view.name()).isEqualTo("项目群");
    assertThat(view.ownerMemberId()).isEqualTo(10L);
    assertThat(view.myRole()).isEqualTo("OWNER");
    assertThat(view.conversationId()).isEqualTo(200L);
    assertThat(view.members()).hasSize(3);
    verify(groupMemberMapper).upsertActiveMembers(1L, 100L, List.of(10L), "OWNER");
    verify(groupMemberMapper).upsertActiveMembers(1L, 100L, List.of(20L, 30L), "MEMBER");
    verify(conversationMemberMapper).insertIgnoreMembers(1L, 200L, List.of(10L, 20L, 30L));
  }

  @Test
  void rejectsInviteeFromAnotherTenantOrInactive() {
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(tenantMemberMapper.selectActiveByTenantAndIds(1L, List.of(99L))).thenReturn(List.of());

    assertThatThrownBy(() -> service.create(1L, 10L, "项目群", List.of(99L)))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40404));
    verify(groupMapper, never()).insert(any(ImGroup.class));
  }

  @Test
  void rejectsGroupLargerThanMemberLimit() {
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    List<Long> tooMany = IntStream.rangeClosed(11, 1010).mapToObj(Long::valueOf).toList();
    when(tenantMemberMapper.selectActiveByTenantAndIds(eq(1L), anyList()))
        .thenAnswer(
            invocation -> {
              List<Long> ids = invocation.getArgument(1);
              return ids.stream().map(id -> member(id, "ACTIVE")).toList();
            });

    assertThatThrownBy(() -> service.create(1L, 10L, "大群", tooMany))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40903));
    verify(groupMapper, never()).insert(any(ImGroup.class));
  }

  @Test
  void rejectsAddMembersByRegularMember() {
    when(groupMapper.selectActiveByTenantAndIdForUpdate(1L, 100L)).thenReturn(group(100L));
    when(tenantMemberMapper.selectByTenantAndId(1L, 20L)).thenReturn(member(20L, "ACTIVE"));
    when(groupMemberMapper.selectActiveRole(1L, 100L, 20L)).thenReturn("MEMBER");

    assertThatThrownBy(() -> service.addMembers(1L, 20L, 100L, List.of(30L)))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40301));
    verify(groupMemberMapper, never())
        .upsertActiveMembers(anyLong(), anyLong(), anyList(), anyString());
  }

  @Test
  void rejectsCapacityOverflowOnAddAndReactivatesLeftMember() {
    when(groupMapper.selectActiveByTenantAndIdForUpdate(1L, 100L)).thenReturn(group(100L));
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(groupMemberMapper.selectActiveRole(1L, 100L, 10L)).thenReturn("OWNER");
    when(tenantMemberMapper.selectActiveByTenantAndIds(1L, List.of(5000L)))
        .thenReturn(List.of(member(5000L, "ACTIVE")));
    when(groupMemberMapper.selectActiveMemberIds(1L, 100L))
        .thenReturn(IntStream.rangeClosed(1, 1000).mapToObj(Long::valueOf).toList());

    assertThatThrownBy(() -> service.addMembers(1L, 10L, 100L, List.of(5000L)))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40903));
    verify(groupMemberMapper, never())
        .upsertActiveMembers(anyLong(), anyLong(), anyList(), anyString());
  }

  @Test
  void adminCannotRemoveAnotherAdmin() {
    when(groupMapper.selectActiveByTenantAndIdForUpdate(1L, 100L)).thenReturn(group(100L));
    when(tenantMemberMapper.selectByTenantAndId(1L, 20L)).thenReturn(member(20L, "ACTIVE"));
    when(groupMemberMapper.selectActiveRole(1L, 100L, 20L)).thenReturn("ADMIN");
    when(groupMemberMapper.selectActiveRole(1L, 100L, 30L)).thenReturn("ADMIN");

    assertThatThrownBy(() -> service.removeMember(1L, 20L, 100L, 30L))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40301));
    verify(groupMemberMapper, never()).markLeftIfActive(anyLong(), anyLong(), anyLong());
  }

  @Test
  void keepsOwnerFromLeavingOrBeingRemoved() {
    when(groupMapper.selectActiveByTenantAndIdForUpdate(1L, 100L)).thenReturn(group(100L));
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(groupMemberMapper.selectActiveRole(1L, 100L, 10L)).thenReturn("OWNER");

    assertThatThrownBy(() -> service.leave(1L, 10L, 100L))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40904));
    assertThatThrownBy(() -> service.removeMember(1L, 10L, 100L, 10L))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40904));
  }

  @Test
  void dismissesGroupAndConversation() {
    when(groupMapper.selectActiveByTenantAndIdForUpdate(1L, 100L)).thenReturn(group(100L));
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(groupMemberMapper.selectActiveRole(1L, 100L, 10L)).thenReturn("OWNER");
    when(conversationMapper.selectByGroupId(1L, 100L)).thenReturn(groupConversation(200L, 100L));

    service.dismiss(1L, 10L, 100L);

    verify(groupMapper).updateStatusIfCurrent(1L, 100L, "ACTIVE", "DISMISSED");
    verify(conversationMapper).updateStatusIfCurrent(1L, 200L, "ACTIVE", "DISMISSED");
    verify(cacheEvictor).evictAfterCommit(1L, 200L);
  }

  @Test
  void addingMembersEvictsGroupMemberCacheAfterCommit() {
    when(groupMapper.selectActiveByTenantAndIdForUpdate(1L, 100L)).thenReturn(group(100L));
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(groupMemberMapper.selectActiveRole(1L, 100L, 10L)).thenReturn("OWNER");
    when(tenantMemberMapper.selectActiveByTenantAndIds(1L, List.of(20L)))
        .thenReturn(List.of(member(20L, "ACTIVE")));
    when(groupMemberMapper.selectActiveMemberIds(1L, 100L)).thenReturn(List.of(10L));
    when(conversationMapper.selectByGroupId(1L, 100L)).thenReturn(groupConversation(200L, 100L));
    when(groupMemberMapper.selectActiveMembers(1L, 100L))
        .thenReturn(
            List.of(groupMemberRow(10L, "Alice", "OWNER"), groupMemberRow(20L, "Bob", "MEMBER")));

    service.addMembers(1L, 10L, 100L, List.of(20L));

    verify(conversationMemberMapper).insertIgnoreMembers(1L, 200L, List.of(20L));
    verify(cacheEvictor).evictAfterCommit(1L, 200L);
  }

  @Test
  void removingMemberEvictsGroupMemberCacheAfterCommit() {
    when(groupMapper.selectActiveByTenantAndIdForUpdate(1L, 100L)).thenReturn(group(100L));
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(groupMemberMapper.selectActiveRole(1L, 100L, 10L)).thenReturn("OWNER");
    when(groupMemberMapper.selectActiveRole(1L, 100L, 20L)).thenReturn("MEMBER");
    when(conversationMapper.selectByGroupId(1L, 100L)).thenReturn(groupConversation(200L, 100L));
    when(groupMemberMapper.selectActiveMembers(1L, 100L))
        .thenReturn(List.of(groupMemberRow(10L, "Alice", "OWNER")));

    service.removeMember(1L, 10L, 100L, 20L);

    verify(groupMemberMapper).markLeftIfActive(1L, 100L, 20L);
    verify(conversationMemberMapper).deleteMember(1L, 200L, 20L);
    verify(cacheEvictor).evictAfterCommit(1L, 200L);
  }

  @Test
  void leavingEvictsGroupMemberCacheAfterCommit() {
    when(groupMapper.selectActiveByTenantAndIdForUpdate(1L, 100L)).thenReturn(group(100L));
    when(tenantMemberMapper.selectByTenantAndId(1L, 20L)).thenReturn(member(20L, "ACTIVE"));
    when(groupMemberMapper.selectActiveRole(1L, 100L, 20L)).thenReturn("MEMBER");
    when(conversationMapper.selectByGroupId(1L, 100L)).thenReturn(groupConversation(200L, 100L));

    service.leave(1L, 20L, 100L);

    verify(groupMemberMapper).markLeftIfActive(1L, 100L, 20L);
    verify(conversationMemberMapper).deleteMember(1L, 200L, 20L);
    verify(cacheEvictor).evictAfterCommit(1L, 200L);
  }

  @Test
  void rejectsUnknownGroupBeforeLoadingMembership() {
    when(groupMapper.selectActiveByTenantAndId(1L, 999L)).thenReturn(null);
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));

    assertThatThrownBy(() -> service.get(1L, 10L, 999L))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40406));
    verifyNoInteractions(groupMemberMapper);
  }

  private static TenantMember member(long id, String status) {
    TenantMember member = new TenantMember();
    member.setId(id);
    member.setTenantId(1L);
    member.setDisplayName("member-" + id);
    member.setStatus(status);
    return member;
  }

  private static ImGroup group(long id) {
    ImGroup group = new ImGroup();
    group.setId(id);
    group.setTenantId(1L);
    group.setName("项目群");
    group.setOwnerMemberId(10L);
    group.setStatus("ACTIVE");
    return group;
  }

  private static ImConversation groupConversation(long id, long groupId) {
    ImConversation conversation = new ImConversation();
    conversation.setId(id);
    conversation.setTenantId(1L);
    conversation.setConversationType("GROUP");
    conversation.setGroupId(groupId);
    conversation.setLastSeq(0L);
    conversation.setStatus("ACTIVE");
    return conversation;
  }

  private static GroupMemberRow groupMemberRow(long memberId, String displayName, String role) {
    GroupMemberRow row = new GroupMemberRow();
    row.setMemberId(memberId);
    row.setDisplayName(displayName);
    row.setRoleCode(role);
    return row;
  }
}
