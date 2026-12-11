package com.nightim.message.conversation.mapper;

import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.conversation.mapper.row.ConversationWatermarkRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** Message 只读取会话与会话成员做发送权限和 seq 分配，会话主数据仍归 Core 维护。 */
@Mapper
public interface MessageConversationMapper {

  /** 锁定会话序号行，保证同一会话内 seq 单调且不重复；事务回滚产生的空号可接受。 */
  @Select(
      """
            SELECT id, conversation_type, last_seq
            FROM im_conversation
            WHERE tenant_id = #{tenantId}
              AND id = #{conversationId}
              AND status = 'ACTIVE'
            FOR UPDATE
            """)
  ConversationRow selectActiveForUpdate(
      @Param("tenantId") long tenantId, @Param("conversationId") long conversationId);

  /** 更新会话最新 seq，调用方须已持有行锁。 */
  @Update(
      """
            UPDATE im_conversation
            SET last_seq = #{seq}
            WHERE tenant_id = #{tenantId}
              AND id = #{conversationId}
            """)
  int updateLastSeq(
      @Param("tenantId") long tenantId,
      @Param("conversationId") long conversationId,
      @Param("seq") long seq);

  /** 统计成员是否在会话中，用于发送权限校验。 */
  @Select(
      """
            SELECT COUNT(*)
            FROM im_conversation_member
            WHERE tenant_id = #{tenantId}
              AND conversation_id = #{conversationId}
              AND member_id = #{memberId}
            """)
  int countMember(
      @Param("tenantId") long tenantId,
      @Param("conversationId") long conversationId,
      @Param("memberId") long memberId);

  /** 查询会话类型，不存在时返回 null。 */
  @Select(
      """
            SELECT conversation_type
            FROM im_conversation
            WHERE tenant_id = #{tenantId}
              AND id = #{conversationId}
            """)
  String selectConversationType(
      @Param("tenantId") long tenantId, @Param("conversationId") long conversationId);

  /** 只读的会话水位快照，供设备增量同步使用；不加锁，避免同步读阻塞发送链路。 */
  @Select(
      """
            SELECT id, conversation_type, last_seq
            FROM im_conversation
            WHERE tenant_id = #{tenantId}
              AND id = #{conversationId}
              AND status = 'ACTIVE'
            """)
  ConversationRow selectActiveById(
      @Param("tenantId") long tenantId, @Param("conversationId") long conversationId);

  /** 当前成员的会话同步清单。last_seq 来自权威写入视图，不能用缓存或只读副本代替。 */
  @Select(
      """
            SELECT c.id, c.conversation_type, c.last_seq
            FROM im_conversation c
            JOIN im_conversation_member m
              ON m.tenant_id = c.tenant_id
             AND m.conversation_id = c.id
            WHERE c.tenant_id = #{tenantId}
              AND m.member_id = #{memberId}
              AND c.status = 'ACTIVE'
            ORDER BY c.updated_at DESC, c.id DESC
            """)
  List<ConversationWatermarkRow> selectActiveWatermarksForMember(
      @Param("tenantId") long tenantId, @Param("memberId") long memberId);

  /** 事务提交后展开接收成员。会话成员跟随当前群成员，发送者不生成接收副本。 */
  @Select(
      """
            SELECT member_id
            FROM im_conversation_member
            WHERE tenant_id = #{tenantId}
              AND conversation_id = #{conversationId}
              AND member_id <> #{senderMemberId}
            ORDER BY member_id
            """)
  List<Long> selectRecipientMemberIds(
      @Param("tenantId") long tenantId,
      @Param("conversationId") long conversationId,
      @Param("senderMemberId") long senderMemberId);

  /**
   * 群聊撤回授权：返回操作者在当前群的活跃角色（OWNER/ADMIN/MEMBER）。 单聊没有群角色，查询返回 null；角色数据仍归 Core 的 im_group_member 维护。
   */
  @Select(
      """
            SELECT gm.role_code
            FROM im_conversation c
            JOIN im_group_member gm
              ON gm.tenant_id = c.tenant_id
             AND gm.group_id = c.group_id
            WHERE c.tenant_id = #{tenantId}
              AND c.id = #{conversationId}
              AND c.conversation_type = 'GROUP'
              AND gm.member_id = #{memberId}
              AND gm.status = 'ACTIVE'
            """)
  String selectGroupRoleCode(
      @Param("tenantId") long tenantId,
      @Param("conversationId") long conversationId,
      @Param("memberId") long memberId);

  /** 搜索权限范围：只返回当前成员仍在的活跃会话。群解散或成员退出后， 历史消息不再参与该成员的全局搜索，但已同步到本地的消息不受影响。 */
  @Select(
      """
            SELECT m.conversation_id
            FROM im_conversation_member m
            JOIN im_conversation c
              ON c.tenant_id = m.tenant_id
             AND c.id = m.conversation_id
            WHERE m.tenant_id = #{tenantId}
              AND m.member_id = #{memberId}
              AND c.status = 'ACTIVE'
            ORDER BY m.conversation_id
            """)
  List<Long> selectActiveConversationIds(
      @Param("tenantId") long tenantId, @Param("memberId") long memberId);

  /** 群成员缓存回源：返回包含发送者的完整成员列表，发送者在展开时过滤。 */
  @Select(
      """
            SELECT member_id
            FROM im_conversation_member
            WHERE tenant_id = #{tenantId}
              AND conversation_id = #{conversationId}
            ORDER BY member_id
            """)
  List<Long> selectMemberIds(
      @Param("tenantId") long tenantId, @Param("conversationId") long conversationId);
}
