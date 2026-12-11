package com.nightim.core.conversation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.core.conversation.dto.ConversationDetailView;
import com.nightim.core.conversation.dto.ConversationSummaryView;
import com.nightim.core.conversation.entity.ImConversation;
import com.nightim.core.conversation.mapper.ImConversationMapper;
import com.nightim.core.conversation.mapper.ImConversationMemberMapper;
import com.nightim.core.conversation.mapper.row.ConversationMemberRow;
import com.nightim.core.conversation.mapper.row.ConversationPeerRow;
import com.nightim.core.conversation.mapper.row.ConversationSummaryRow;
import com.nightim.core.group.entity.ImGroup;
import com.nightim.core.group.mapper.ImGroupMapper;
import com.nightim.core.member.entity.TenantMember;
import com.nightim.core.member.mapper.TenantMemberMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConversationServiceTest {

  private final ImConversationMapper conversationMapper = mock(ImConversationMapper.class);
  private final ImConversationMemberMapper conversationMemberMapper =
      mock(ImConversationMemberMapper.class);
  private final ImGroupMapper groupMapper = mock(ImGroupMapper.class);
  private final TenantMemberMapper tenantMemberMapper = mock(TenantMemberMapper.class);
  private final ConversationService service =
      new ConversationService(
          conversationMapper, conversationMemberMapper, groupMapper, tenantMemberMapper);

  @Test
  void createsSingleConversationWithNormalizedKeyAndBothMembers() {
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(tenantMemberMapper.selectByTenantAndId(1L, 20L)).thenReturn(member(20L, "ACTIVE"));
    when(conversationMapper.selectBySingleKey(1L, "10:20")).thenReturn(singleConversation(200L));
    when(conversationMemberMapper.selectMembers(1L, 200L))
        .thenReturn(
            List.of(conversationMemberRow(10L, "Alice"), conversationMemberRow(20L, "Bob")));

    ConversationDetailView view = service.getOrCreateSingle(1L, 10L, 20L);

    assertThat(view.conversationId()).isEqualTo(200L);
    assertThat(view.conversationType()).isEqualTo("SINGLE");
    assertThat(view.peerMemberId()).isEqualTo(20L);
    assertThat(view.title()).isEqualTo("Bob");
    assertThat(view.memberCount()).isEqualTo(2);
    verify(conversationMapper).insertSingleIfAbsent(1L, "10:20");
    verify(conversationMemberMapper).insertIgnoreMembers(1L, 200L, List.of(10L, 20L));
  }

  @Test
  void rejectsSingleConversationWithSelf() {
    assertThatThrownBy(() -> service.getOrCreateSingle(1L, 10L, 10L))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40001));
    verifyNoInteractions(conversationMapper, conversationMemberMapper, tenantMemberMapper);
  }

  @Test
  void rejectsPeerThatIsNotActiveInTenant() {
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(tenantMemberMapper.selectByTenantAndId(1L, 20L)).thenReturn(member(20L, "DISABLED"));

    assertThatThrownBy(() -> service.getOrCreateSingle(1L, 10L, 20L))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40404));
    verify(conversationMapper, org.mockito.Mockito.never())
        .insertSingleIfAbsent(anyLong(), anyString());
  }

  @Test
  void listsSingleAndGroupConversationsWithTitles() {
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(conversationMapper.selectActiveByMember(1L, 10L))
        .thenReturn(
            List.of(
                summaryRow(200L, "SINGLE", null, null, 2, 0L),
                summaryRow(300L, "GROUP", 100L, "项目群", 3, 5L)));
    when(conversationMemberMapper.selectPeers(1L, List.of(200L), 10L))
        .thenReturn(List.of(peerRow(200L, 20L, "Bob")));

    List<ConversationSummaryView> views = service.list(1L, 10L);

    assertThat(views).extracting(ConversationSummaryView::title).containsExactly("Bob", "项目群");
    assertThat(views.get(0).peerMemberId()).isEqualTo(20L);
    assertThat(views.get(0).memberCount()).isEqualTo(2);
    assertThat(views.get(1).groupId()).isEqualTo(100L);
    assertThat(views.get(1).lastSeq()).isEqualTo(5L);
  }

  @Test
  void rejectsConversationAccessForNonMember() {
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(conversationMapper.selectActiveByTenantAndId(1L, 200L))
        .thenReturn(singleConversation(200L));
    when(conversationMemberMapper.countMember(1L, 200L, 10L)).thenReturn(0);

    assertThatThrownBy(() -> service.get(1L, 10L, 200L))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40301));
    verifyNoInteractions(groupMapper);
  }

  @Test
  void rejectsUnknownConversation() {
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(conversationMapper.selectActiveByTenantAndId(1L, 999L)).thenReturn(null);

    assertThatThrownBy(() -> service.get(1L, 10L, 999L))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40407));
    verifyNoInteractions(conversationMemberMapper, groupMapper);
  }

  @Test
  void groupConversationDetailUsesGroupName() {
    when(tenantMemberMapper.selectByTenantAndId(1L, 10L)).thenReturn(member(10L, "ACTIVE"));
    when(conversationMapper.selectActiveByTenantAndId(1L, 300L))
        .thenReturn(groupConversation(300L, 100L));
    when(conversationMemberMapper.countMember(1L, 300L, 10L)).thenReturn(1);
    when(conversationMemberMapper.selectMembers(1L, 300L))
        .thenReturn(
            List.of(conversationMemberRow(10L, "Alice"), conversationMemberRow(20L, "Bob")));
    ImGroup group = new ImGroup();
    group.setId(100L);
    group.setTenantId(1L);
    group.setName("项目群");
    group.setStatus("ACTIVE");
    when(groupMapper.selectActiveByTenantAndId(1L, 100L)).thenReturn(group);

    ConversationDetailView view = service.get(1L, 10L, 300L);

    assertThat(view.title()).isEqualTo("项目群");
    assertThat(view.groupId()).isEqualTo(100L);
    assertThat(view.peerMemberId()).isNull();
    assertThat(view.members()).hasSize(2);
  }

  private static TenantMember member(long id, String status) {
    TenantMember member = new TenantMember();
    member.setId(id);
    member.setTenantId(1L);
    member.setDisplayName("member-" + id);
    member.setStatus(status);
    return member;
  }

  private static ImConversation singleConversation(long id) {
    ImConversation conversation = new ImConversation();
    conversation.setId(id);
    conversation.setTenantId(1L);
    conversation.setConversationType("SINGLE");
    conversation.setSingleKey("10:20");
    conversation.setLastSeq(0L);
    conversation.setStatus("ACTIVE");
    return conversation;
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

  private static ConversationSummaryRow summaryRow(
      long conversationId,
      String type,
      Long groupId,
      String groupName,
      int memberCount,
      long lastSeq) {
    ConversationSummaryRow row = new ConversationSummaryRow();
    row.setConversationId(conversationId);
    row.setConversationType(type);
    row.setGroupId(groupId);
    row.setGroupName(groupName);
    row.setMemberCount(memberCount);
    row.setLastSeq(lastSeq);
    return row;
  }

  private static ConversationPeerRow peerRow(
      long conversationId, long memberId, String displayName) {
    ConversationPeerRow row = new ConversationPeerRow();
    row.setConversationId(conversationId);
    row.setMemberId(memberId);
    row.setDisplayName(displayName);
    return row;
  }

  private static ConversationMemberRow conversationMemberRow(long memberId, String displayName) {
    ConversationMemberRow row = new ConversationMemberRow();
    row.setMemberId(memberId);
    row.setDisplayName(displayName);
    return row;
  }
}
