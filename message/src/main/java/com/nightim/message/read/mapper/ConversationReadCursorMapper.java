package com.nightim.message.read.mapper;

import com.nightim.message.read.mapper.row.UnreadCursorRow;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 成员级会话已读水位。只服务未读数/红点，不替代 im_message_read_receipt， 也不作为设备级消息同步游标。 */
@Mapper
public interface ConversationReadCursorMapper {

  /** 推进成员已读水位：不存在则插入，存在则取较大值，重复调用幂等。 */
  @Insert(
      """
            INSERT INTO im_conversation_read_cursor
                (tenant_id, conversation_id, member_id, last_read_seq)
            VALUES
                (#{tenantId}, #{conversationId}, #{memberId}, #{seq})
            ON DUPLICATE KEY UPDATE
                last_read_seq = GREATEST(last_read_seq, #{seq})
            """)
  int advance(
      @Param("tenantId") long tenantId,
      @Param("conversationId") long conversationId,
      @Param("memberId") long memberId,
      @Param("seq") long seq);

  /** 当前成员所有活跃会话的水位快照；没有水位记录按 0 返回。 */
  @Select(
      """
            SELECT c.id AS conversation_id,
                   c.last_seq,
                   COALESCE(r.last_read_seq, 0) AS last_read_seq
            FROM im_conversation c
            JOIN im_conversation_member m
              ON m.tenant_id = c.tenant_id
             AND m.conversation_id = c.id
            LEFT JOIN im_conversation_read_cursor r
              ON r.tenant_id = c.tenant_id
             AND r.conversation_id = c.id
             AND r.member_id = m.member_id
            WHERE c.tenant_id = #{tenantId}
              AND m.member_id = #{memberId}
              AND c.status = 'ACTIVE'
            ORDER BY c.updated_at DESC, c.id DESC
            """)
  List<UnreadCursorRow> selectUnreadForMember(
      @Param("tenantId") long tenantId, @Param("memberId") long memberId);
}
