package com.nightim.core.group.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.nightim.core.group.entity.ImGroup;
import com.nightim.core.group.mapper.row.GroupSummaryRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 群组读写。所有查询强制带 tenant_id；群成员变更前用 FOR UPDATE 锁群行，串行化容量与角色校验。 */
@Mapper
public interface ImGroupMapper extends BaseMapper<ImGroup> {

  /** 按租户与 ID 查询 ACTIVE 群。 */
  @Select(
      """
            SELECT id, tenant_id, name, owner_member_id, status, created_at, updated_at
            FROM im_group
            WHERE tenant_id = #{tenantId}
              AND id = #{groupId}
              AND status = 'ACTIVE'
            """)
  ImGroup selectActiveByTenantAndId(
      @Param("tenantId") long tenantId, @Param("groupId") long groupId);

  /** 加行锁查询 ACTIVE 群，用于串行化成员变更。 */
  @Select(
      """
            SELECT id, tenant_id, name, owner_member_id, status, created_at, updated_at
            FROM im_group
            WHERE tenant_id = #{tenantId}
              AND id = #{groupId}
              AND status = 'ACTIVE'
            FOR UPDATE
            """)
  ImGroup selectActiveByTenantAndIdForUpdate(
      @Param("tenantId") long tenantId, @Param("groupId") long groupId);

  /** 查询成员所在的 ACTIVE 群及会话。 */
  @Select(
      """
            SELECT g.id AS group_id,
                   g.name,
                   g.owner_member_id,
                   gm.role_code AS my_role,
                   c.id AS conversation_id,
                   (SELECT COUNT(*)
                    FROM im_group_member m
                    WHERE m.tenant_id = g.tenant_id
                      AND m.group_id = g.id
                      AND m.status = 'ACTIVE') AS member_count,
                   g.created_at
            FROM im_group g
            JOIN im_group_member gm
              ON gm.tenant_id = g.tenant_id
             AND gm.group_id = g.id
             AND gm.member_id = #{memberId}
             AND gm.status = 'ACTIVE'
            JOIN im_conversation c
              ON c.tenant_id = g.tenant_id
             AND c.group_id = g.id
             AND c.conversation_type = 'GROUP'
             AND c.status = 'ACTIVE'
            WHERE g.tenant_id = #{tenantId}
              AND g.status = 'ACTIVE'
            ORDER BY g.updated_at DESC, g.id DESC
            """)
  List<GroupSummaryRow> selectActiveByMember(
      @Param("tenantId") long tenantId, @Param("memberId") long memberId);

  /** 统计群内 ACTIVE 成员数量。 */
  @Select(
      """
            SELECT COUNT(*)
            FROM im_group_member
            WHERE tenant_id = #{tenantId}
              AND group_id = #{groupId}
              AND status = 'ACTIVE'
            """)
  int countActiveMembers(@Param("tenantId") long tenantId, @Param("groupId") long groupId);

  /** 仅当当前状态匹配时才更新群状态，返回影响行数。 */
  @Update(
      """
            UPDATE im_group
            SET status = #{targetStatus}
            WHERE tenant_id = #{tenantId}
              AND id = #{groupId}
              AND status = #{currentStatus}
            """)
  int updateStatusIfCurrent(
      @Param("tenantId") long tenantId,
      @Param("groupId") long groupId,
      @Param("currentStatus") String currentStatus,
      @Param("targetStatus") String targetStatus);
}
