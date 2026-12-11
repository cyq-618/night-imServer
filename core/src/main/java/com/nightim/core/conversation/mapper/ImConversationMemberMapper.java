package com.nightim.core.conversation.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.nightim.core.conversation.entity.ImConversationMember;
import com.nightim.core.conversation.mapper.row.ConversationMemberRow;
import com.nightim.core.conversation.mapper.row.ConversationPeerRow;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ImConversationMemberMapper extends BaseMapper<ImConversationMember> {

  /** 批量插入会话成员，已存在则忽略。 */
  @Insert(
      """
            <script>
            INSERT IGNORE INTO im_conversation_member (tenant_id, conversation_id, member_id)
            VALUES
            <foreach collection="memberIds" item="memberId" separator=",">
                (#{tenantId}, #{conversationId}, #{memberId})
            </foreach>
            </script>
            """)
  int insertIgnoreMembers(
      @Param("tenantId") long tenantId,
      @Param("conversationId") long conversationId,
      @Param("memberIds") List<Long> memberIds);

  /** 删除指定会话成员。 */
  @Delete(
      """
            DELETE FROM im_conversation_member
            WHERE tenant_id = #{tenantId}
              AND conversation_id = #{conversationId}
              AND member_id = #{memberId}
            """)
  int deleteMember(
      @Param("tenantId") long tenantId,
      @Param("conversationId") long conversationId,
      @Param("memberId") long memberId);

  /** 统计成员是否属于指定会话。 */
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

  /** 查询会话成员明细，按加入时间排序。 */
  @Select(
      """
            SELECT cm.member_id, tm.display_name, tm.avatar_url, tm.member_no, cm.joined_at
            FROM im_conversation_member cm
            JOIN tenant_member tm
              ON tm.tenant_id = cm.tenant_id
             AND tm.id = cm.member_id
            WHERE cm.tenant_id = #{tenantId}
              AND cm.conversation_id = #{conversationId}
            ORDER BY cm.joined_at, cm.id
            """)
  List<ConversationMemberRow> selectMembers(
      @Param("tenantId") long tenantId, @Param("conversationId") long conversationId);

  /** 批量查询单聊中除指定成员外的对端成员。 */
  @Select(
      """
            <script>
            SELECT cm.conversation_id, cm.member_id, tm.display_name, tm.avatar_url
            FROM im_conversation_member cm
            JOIN tenant_member tm
              ON tm.tenant_id = cm.tenant_id
             AND tm.id = cm.member_id
            WHERE cm.tenant_id = #{tenantId}
              AND cm.member_id &lt;&gt; #{excludeMemberId}
              AND cm.conversation_id IN
              <foreach collection="conversationIds" item="conversationId" open="(" separator="," close=")">
                  #{conversationId}
              </foreach>
            </script>
            """)
  List<ConversationPeerRow> selectPeers(
      @Param("tenantId") long tenantId,
      @Param("conversationIds") List<Long> conversationIds,
      @Param("excludeMemberId") long excludeMemberId);
}
