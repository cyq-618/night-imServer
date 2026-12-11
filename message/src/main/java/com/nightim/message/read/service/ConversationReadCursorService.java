package com.nightim.message.read.service;

import com.nightim.common.error.BusinessException;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.error.MessageErrorCode;
import com.nightim.message.read.dto.ConversationReadCursorView;
import com.nightim.message.read.dto.ConversationUnreadView;
import com.nightim.message.read.mapper.ConversationReadCursorMapper;
import com.nightim.message.read.mapper.row.UnreadCursorRow;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 成员级会话已读水位：为未读数/红点提供快速统计。
 *
 * <p>水位只是辅助数据，不替代逐消息已读回执，也不作为设备同步游标； 未读数按 last_seq - last_read_seq 近似计算，允许 seq 跳号产生少量偏差。
 */
@Service
public class ConversationReadCursorService {

  private final ConversationReadCursorMapper cursorMapper;
  private final MessageConversationMapper conversationMapper;

  /** 创建已读水位服务。 */
  public ConversationReadCursorService(
      ConversationReadCursorMapper cursorMapper, MessageConversationMapper conversationMapper) {
    this.cursorMapper = cursorMapper;
    this.conversationMapper = conversationMapper;
  }

  /** 推进成员已读水位，取较大值保证重复调用幂等；seq 非正数时忽略。 */
  public void advance(long tenantId, long conversationId, long memberId, long seq) {
    if (seq <= 0) {
      return;
    }
    cursorMapper.advance(tenantId, conversationId, memberId, seq);
  }

  /** 查询成员所有活跃会话的未读情况；没有水位记录按 0 处理。 */
  public List<ConversationUnreadView> listUnread(long tenantId, long memberId) {
    return cursorMapper.selectUnreadForMember(tenantId, memberId).stream()
        .map(ConversationReadCursorService::toView)
        .toList();
  }

  /** 整个会话标记已读：把水位推进到当前 last_seq，新到达的消息仍算未读。 */
  @Transactional
  public ConversationReadCursorView markRead(long tenantId, long memberId, long conversationId) {
    ConversationRow conversation = conversationMapper.selectActiveById(tenantId, conversationId);
    if (conversation == null) {
      throw new BusinessException(MessageErrorCode.CONVERSATION_NOT_FOUND);
    }
    if (conversationMapper.countMember(tenantId, conversationId, memberId) == 0) {
      throw new BusinessException(MessageErrorCode.NOT_CONVERSATION_MEMBER);
    }
    long lastSeq = conversation.getLastSeq() == null ? 0L : conversation.getLastSeq();
    advance(tenantId, conversationId, memberId, lastSeq);
    return new ConversationReadCursorView(conversationId, lastSeq);
  }

  /** 把查询行转换为未读视图，负数差值按 0 处理。 */
  private static ConversationUnreadView toView(UnreadCursorRow row) {
    long lastSeq = row.getLastSeq() == null ? 0L : row.getLastSeq();
    long lastReadSeq = row.getLastReadSeq() == null ? 0L : row.getLastReadSeq();
    long unreadCount = Math.max(lastSeq - lastReadSeq, 0L);
    return new ConversationUnreadView(
        row.getConversationId(), lastSeq, lastReadSeq, unreadCount, unreadCount > 0);
  }
}
