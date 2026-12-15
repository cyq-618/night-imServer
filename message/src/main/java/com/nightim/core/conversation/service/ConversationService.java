package com.nightim.core.conversation.service;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.core.conversation.dto.ConversationDetailView;
import com.nightim.core.conversation.dto.ConversationMemberView;
import com.nightim.core.conversation.dto.ConversationSummaryView;
import com.nightim.core.conversation.entity.ImConversation;
import com.nightim.core.conversation.mapper.ImConversationMapper;
import com.nightim.core.conversation.mapper.ImConversationMemberMapper;
import com.nightim.core.conversation.mapper.row.ConversationMemberRow;
import com.nightim.core.conversation.mapper.row.ConversationPeerRow;
import com.nightim.core.conversation.mapper.row.ConversationSummaryRow;
import com.nightim.core.error.CoreErrorCode;
import com.nightim.core.group.entity.ImGroup;
import com.nightim.core.group.mapper.ImGroupMapper;
import com.nightim.core.member.entity.TenantMember;
import com.nightim.core.member.mapper.TenantMemberMapper;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConversationService {

  private static final Logger log = LoggerFactory.getLogger(ConversationService.class);

  private final ImConversationMapper conversationMapper;
  private final ImConversationMemberMapper conversationMemberMapper;
  private final ImGroupMapper groupMapper;
  private final TenantMemberMapper tenantMemberMapper;

  /** 创建会话服务。 */
  public ConversationService(
      ImConversationMapper conversationMapper,
      ImConversationMemberMapper conversationMemberMapper,
      ImGroupMapper groupMapper,
      TenantMemberMapper tenantMemberMapper) {
    this.conversationMapper = conversationMapper;
    this.conversationMemberMapper = conversationMemberMapper;
    this.groupMapper = groupMapper;
    this.tenantMemberMapper = tenantMemberMapper;
  }

  /**
   * 单聊 get-or-create。唯一性由 UNIQUE(tenant_id, single_key) 保证，并发重复发起只会得到同一个会话。 单聊由通讯录驱动，双方必须是同租户
   * ACTIVE 成员，不存在好友申请流程。
   */
  @Transactional("coreTransactionManager")
  public ConversationDetailView getOrCreateSingle(
      long tenantId, long actorMemberId, Long peerMemberId) {
    if (peerMemberId == null || peerMemberId <= 0 || peerMemberId == actorMemberId) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    requireActiveTenantMember(tenantId, actorMemberId);
    requireActivePeer(tenantId, peerMemberId);

    String singleKey = singleKeyOf(actorMemberId, peerMemberId);
    conversationMapper.insertSingleIfAbsent(tenantId, singleKey);
    ImConversation conversation = conversationMapper.selectBySingleKey(tenantId, singleKey);
    if (conversation == null) {
      throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
    }
    conversationMemberMapper.insertIgnoreMembers(
        tenantId, conversation.getId(), List.of(actorMemberId, peerMemberId));

    log.info(
        "Single conversation opened: tenantId={}, conversationId={}, operatorMemberId={}, peerMemberId={}",
        tenantId,
        conversation.getId(),
        actorMemberId,
        peerMemberId);
    return loadDetail(tenantId, conversation, actorMemberId);
  }

  /** 列出我的活跃会话；单聊额外回填对方成员 ID 与头像作为标题来源。 */
  public List<ConversationSummaryView> list(long tenantId, long actorMemberId) {
    requireActiveTenantMember(tenantId, actorMemberId);
    List<ConversationSummaryRow> rows =
        conversationMapper.selectActiveByMember(tenantId, actorMemberId);
    List<Long> singleConversationIds =
        rows.stream()
            .filter(row -> "SINGLE".equals(row.getConversationType()))
            .map(ConversationSummaryRow::getConversationId)
            .toList();
    Map<Long, ConversationPeerRow> peerByConversation =
        singleConversationIds.isEmpty()
            ? Map.of()
            : conversationMemberMapper
                .selectPeers(tenantId, singleConversationIds, actorMemberId)
                .stream()
                .collect(
                    Collectors.toMap(
                        ConversationPeerRow::getConversationId,
                        Function.identity(),
                        (first, ignored) -> first));
    return rows.stream().map(row -> toSummary(row, peerByConversation)).toList();
  }

  /** 查询会话详情与成员；非会话成员返回 403，会话不存在或已解散返回 404。 */
  public ConversationDetailView get(long tenantId, long actorMemberId, long conversationId) {
    requireActiveTenantMember(tenantId, actorMemberId);
    ImConversation conversation =
        conversationMapper.selectActiveByTenantAndId(tenantId, conversationId);
    if (conversation == null) {
      throw new BusinessException(CoreErrorCode.CONVERSATION_NOT_FOUND);
    }
    if (conversationMemberMapper.countMember(tenantId, conversationId, actorMemberId) == 0) {
      throw new BusinessException(CommonErrorCode.FORBIDDEN);
    }
    return loadDetail(tenantId, conversation, actorMemberId);
  }

  /** 会话行转列表项：群聊取群名，单聊取对方展示名，缺失时用占位标题兜底。 */
  private ConversationSummaryView toSummary(
      ConversationSummaryRow row, Map<Long, ConversationPeerRow> peerByConversation) {
    Long peerMemberId = null;
    String peerAvatarUrl = null;
    String title;
    if ("GROUP".equals(row.getConversationType())) {
      title = row.getGroupName() == null ? "群聊" : row.getGroupName();
    } else {
      ConversationPeerRow peer = peerByConversation.get(row.getConversationId());
      peerMemberId = peer == null ? null : peer.getMemberId();
      peerAvatarUrl = peer == null ? null : peer.getAvatarUrl();
      title = peer == null ? "单聊" : peer.getDisplayName();
    }
    return new ConversationSummaryView(
        row.getConversationId(),
        row.getConversationType(),
        row.getGroupId(),
        title,
        peerMemberId,
        peerAvatarUrl,
        row.getMemberCount() == null ? 0 : row.getMemberCount(),
        row.getLastSeq() == null ? 0L : row.getLastSeq(),
        row.getCreatedAt(),
        row.getUpdatedAt());
  }

  /** 组装会话详情；群聊标题取群名，单聊取非查看者的另一方。 */
  private ConversationDetailView loadDetail(
      long tenantId, ImConversation conversation, long viewerMemberId) {
    List<ConversationMemberRow> memberRows =
        conversationMemberMapper.selectMembers(tenantId, conversation.getId());
    List<ConversationMemberView> members =
        memberRows.stream()
            .map(
                row ->
                    new ConversationMemberView(
                        row.getMemberId(),
                        row.getDisplayName(),
                        row.getAvatarUrl(),
                        row.getMemberNo(),
                        row.getJoinedAt()))
            .toList();

    Long peerMemberId = null;
    String title;
    if ("GROUP".equals(conversation.getConversationType())) {
      ImGroup group =
          conversation.getGroupId() == null
              ? null
              : groupMapper.selectActiveByTenantAndId(tenantId, conversation.getGroupId());
      title = group == null ? "群聊" : group.getName();
    } else {
      ConversationMemberRow peer =
          memberRows.stream()
              .filter(row -> !row.getMemberId().equals(viewerMemberId))
              .findFirst()
              .orElse(null);
      peerMemberId = peer == null ? null : peer.getMemberId();
      title = peer == null ? "单聊" : peer.getDisplayName();
    }

    return new ConversationDetailView(
        conversation.getId(),
        conversation.getConversationType(),
        conversation.getGroupId(),
        title,
        peerMemberId,
        members.size(),
        conversation.getLastSeq() == null ? 0L : conversation.getLastSeq(),
        conversation.getCreatedAt(),
        members);
  }

  /** 校验操作者属于本租户且为 ACTIVE，否则按无权限拒绝。 */
  private void requireActiveTenantMember(long tenantId, long memberId) {
    TenantMember member = tenantMemberMapper.selectByTenantAndId(tenantId, memberId);
    if (member == null || !"ACTIVE".equals(member.getStatus())) {
      throw new BusinessException(CommonErrorCode.FORBIDDEN);
    }
  }

  /** 校验对方是同租户 ACTIVE 成员；跨租户或已禁用统一按不存在处理。 */
  private void requireActivePeer(long tenantId, long peerMemberId) {
    TenantMember peer = tenantMemberMapper.selectByTenantAndId(tenantId, peerMemberId);
    if (peer == null || !"ACTIVE".equals(peer.getStatus())) {
      // 跨租户或已禁用成员统一按“不存在”处理，避免泄露其他租户的成员信息。
      throw new BusinessException(CoreErrorCode.MEMBER_NOT_FOUND);
    }
  }

  /** 生成单聊唯一键：较小成员 ID 在前，保证双向一致。 */
  private static String singleKeyOf(long memberA, long memberB) {
    long min = Math.min(memberA, memberB);
    long max = Math.max(memberA, memberB);
    return min + ":" + max;
  }
}
