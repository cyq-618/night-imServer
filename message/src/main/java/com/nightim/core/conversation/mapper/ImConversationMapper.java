package com.nightim.core.conversation.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.nightim.core.conversation.entity.ImConversation;
import com.nightim.core.conversation.mapper.row.ConversationSummaryRow;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ImConversationMapper extends BaseMapper<ImConversation> {

  /** 按租户与 ID 查询 ACTIVE 会话。 */
  @Select(
      """
            SELECT id, tenant_id, conversation_type, group_id, single_key, last_seq, status, created_at, updated_at
            FROM im_conversation
            WHERE tenant_id = #{tenantId}
              AND id = #{conversationId}
              AND status = 'ACTIVE'
            """)
  ImConversation selectActiveByTenantAndId(
      @Param("tenantId") long tenantId, @Param("conversationId") long conversationId);

  /** 按单聊唯一键查询会话。 */
  @Select(
      """
            SELECT id, tenant_id, conversation_type, group_id, single_key, last_seq, status, created_at, updated_at
            FROM im_conversation
            WHERE tenant_id = #{tenantId}
              AND single_key = #{singleKey}
            """)
  ImConversation selectBySingleKey(
      @Param("tenantId") long tenantId, @Param("singleKey") String singleKey);

  /** 按群 ID 查询群会话。 */
  @Select(
      """
            SELECT id, tenant_id, conversation_type, group_id, single_key, last_seq, status, created_at, updated_at
            FROM im_conversation
            WHERE tenant_id = #{tenantId}
              AND group_id = #{groupId}
              AND conversation_type = 'GROUP'
            """)
  ImConversation selectByGroupId(@Param("tenantId") long tenantId, @Param("groupId") long groupId);

  /**
   * 单聊 get-or-create：依赖 UNIQUE(tenant_id, single_key) 防并发重复。 命中唯一键时用 LAST_INSERT_ID(id) 把已有会话 id
   * 写入连接会话，随后按 single_key 再查完整记录。
   */
  @Insert(
      """
            INSERT INTO im_conversation (tenant_id, conversation_type, group_id, single_key, last_seq, status)
            VALUES (#{tenantId}, 'SINGLE', NULL, #{singleKey}, 0, 'ACTIVE')
            ON DUPLICATE KEY UPDATE id = LAST_INSERT_ID(id)
            """)
  int insertSingleIfAbsent(@Param("tenantId") long tenantId, @Param("singleKey") String singleKey);

  /** 查询成员所在的所有 ACTIVE 会话，按更新时间倒序。 */
  @Select(
      """
            SELECT c.id AS conversation_id,
                   c.conversation_type,
                   c.group_id,
                   c.last_seq,
                   g.name AS group_name,
                   (SELECT COUNT(*)
                    FROM im_conversation_member x
                    WHERE x.tenant_id = c.tenant_id
                      AND x.conversation_id = c.id) AS member_count,
                   c.created_at,
                   c.updated_at
            FROM im_conversation c
            JOIN im_conversation_member cm
              ON cm.tenant_id = c.tenant_id
             AND cm.conversation_id = c.id
             AND cm.member_id = #{memberId}
            LEFT JOIN im_group g
              ON g.tenant_id = c.tenant_id
             AND g.id = c.group_id
             AND g.status = 'ACTIVE'
            WHERE c.tenant_id = #{tenantId}
              AND c.status = 'ACTIVE'
            ORDER BY c.updated_at DESC, c.id DESC
            """)
  List<ConversationSummaryRow> selectActiveByMember(
      @Param("tenantId") long tenantId, @Param("memberId") long memberId);

  /** 仅当当前状态匹配时才更新会话状态，返回影响行数。 */
  @Update(
      """
            UPDATE im_conversation
            SET status = #{targetStatus}
            WHERE tenant_id = #{tenantId}
              AND id = #{conversationId}
              AND status = #{currentStatus}
            """)
  int updateStatusIfCurrent(
      @Param("tenantId") long tenantId,
      @Param("conversationId") long conversationId,
      @Param("currentStatus") String currentStatus,
      @Param("targetStatus") String targetStatus);
}
