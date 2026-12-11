package com.nightim.message.recall.service;

import com.nightim.common.event.MessageRecalledEvent;
import com.nightim.message.conversation.cache.GroupMemberCache;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.message.mq.MessageEventPublisher;
import com.nightim.message.recall.dto.RecallOutcome;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 撤回事件的目标成员展开。群聊跟随当前成员缓存，单聊包含发送者（多端回声）与对方； 只发布一条带目标列表的事件，Dispatch 再按成员展开在线设备，不在 Message 生成副本。 */
@Service
public class MessageRecallEventService {

  private static final Logger log = LoggerFactory.getLogger(MessageRecallEventService.class);

  private static final String GROUP = "GROUP";

  private final MessageConversationMapper conversationMapper;
  private final GroupMemberCache groupMemberCache;
  private final MessageEventPublisher publisher;

  /** 创建撤回事件服务。 */
  public MessageRecallEventService(
      MessageConversationMapper conversationMapper,
      GroupMemberCache groupMemberCache,
      MessageEventPublisher publisher) {
    this.conversationMapper = conversationMapper;
    this.groupMemberCache = groupMemberCache;
    this.publisher = publisher;
  }

  /** 展开撤回目标成员后只发布一条事件；会话已不存在或无目标时静默返回。 */
  public void publish(RecallOutcome outcome) {
    String conversationType =
        conversationMapper.selectConversationType(outcome.tenantId(), outcome.conversationId());
    if (conversationType == null) {
      return;
    }
    List<Long> targetMemberIds = targetMemberIds(outcome, conversationType);
    if (targetMemberIds.isEmpty()) {
      return;
    }
    publisher.publish(
        new MessageRecalledEvent(
            outcome.messageUuid() + "|R|" + outcome.recalledAt(),
            outcome.tenantId(),
            outcome.conversationId(),
            conversationType,
            outcome.messageUuid(),
            outcome.seq(),
            outcome.senderMemberId(),
            outcome.operatorMemberId(),
            outcome.recalledAt(),
            targetMemberIds));
    log.debug(
        "Message recalled event published: tenantId={}, conversationId={}, messageId={}, targets={}",
        outcome.tenantId(),
        outcome.conversationId(),
        outcome.messageUuid(),
        targetMemberIds.size());
  }

  /** 群聊取当前成员缓存，单聊取发送者（多端回声）与对端；不在 Message 生成副本。 */
  private List<Long> targetMemberIds(RecallOutcome outcome, String conversationType) {
    if (GROUP.equals(conversationType)) {
      return groupMemberCache.getMemberIds(outcome.tenantId(), outcome.conversationId());
    }
    LinkedHashSet<Long> memberIds = new LinkedHashSet<>();
    memberIds.add(outcome.senderMemberId());
    memberIds.addAll(
        conversationMapper.selectRecipientMemberIds(
            outcome.tenantId(), outcome.conversationId(), outcome.senderMemberId()));
    return new ArrayList<>(memberIds);
  }
}
