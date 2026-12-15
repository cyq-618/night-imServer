package com.nightim.core.group.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.nightim.core.group.entity.ImGroupMember;
import com.nightim.core.group.mapper.row.GroupMemberRow;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ImGroupMemberMapper extends BaseMapper<ImGroupMember> {

  /** 加入或重新加入群。LEFT 后重新加入按 MEMBER 计算，避免离群管理员自动复职； 已在群内的成员保持原角色，重复邀请不会把管理员降级。 */
  @Insert(
      """
            <script>
            INSERT INTO im_group_member (tenant_id, group_id, member_id, role_code, status)
            VALUES
            <foreach collection="memberIds" item="memberId" separator=",">
                (#{tenantId}, #{groupId}, #{memberId}, #{roleCode}, 'ACTIVE')
            </foreach>
            ON DUPLICATE KEY UPDATE
                role_code = IF(status = 'ACTIVE', role_code, #{roleCode}),
                joined_at = IF(status = 'ACTIVE', joined_at, CURRENT_TIMESTAMP(3)),
                status = 'ACTIVE',
                left_at = NULL
            </script>
            """)
  int upsertActiveMembers(
      @Param("tenantId") long tenantId,
      @Param("groupId") long groupId,
      @Param("memberIds") List<Long> memberIds,
      @Param("roleCode") String roleCode);

  /** 查询群内 ACTIVE 成员 ID 列表。 */
  @Select(
      """
            SELECT member_id
            FROM im_group_member
            WHERE tenant_id = #{tenantId}
              AND group_id = #{groupId}
              AND status = 'ACTIVE'
            """)
  List<Long> selectActiveMemberIds(
      @Param("tenantId") long tenantId, @Param("groupId") long groupId);

  /** 查询成员在群内的 ACTIVE 角色，非成员返回 null。 */
  @Select(
      """
            SELECT role_code
            FROM im_group_member
            WHERE tenant_id = #{tenantId}
              AND group_id = #{groupId}
              AND member_id = #{memberId}
              AND status = 'ACTIVE'
            """)
  String selectActiveRole(
      @Param("tenantId") long tenantId,
      @Param("groupId") long groupId,
      @Param("memberId") long memberId);

  /** 查询群成员明细，按角色、加入时间排序。 */
  @Select(
      """
            SELECT gm.member_id, tm.display_name, tm.avatar_url, tm.member_no, gm.role_code, gm.joined_at
            FROM im_group_member gm
            JOIN tenant_member tm
              ON tm.tenant_id = gm.tenant_id
             AND tm.id = gm.member_id
            WHERE gm.tenant_id = #{tenantId}
              AND gm.group_id = #{groupId}
              AND gm.status = 'ACTIVE'
            ORDER BY FIELD(gm.role_code, 'OWNER', 'ADMIN', 'MEMBER'), gm.joined_at, gm.id
            """)
  List<GroupMemberRow> selectActiveMembers(
      @Param("tenantId") long tenantId, @Param("groupId") long groupId);

  /** 将 ACTIVE 成员标记为已离群，返回影响行数。 */
  @Update(
      """
            UPDATE im_group_member
            SET status = 'LEFT',
                left_at = CURRENT_TIMESTAMP(3)
            WHERE tenant_id = #{tenantId}
              AND group_id = #{groupId}
              AND member_id = #{memberId}
              AND status = 'ACTIVE'
            """)
  int markLeftIfActive(
      @Param("tenantId") long tenantId,
      @Param("groupId") long groupId,
      @Param("memberId") long memberId);

  /** 更新 ACTIVE 成员的群内角色，返回影响行数。 */
  @Update(
      """
            UPDATE im_group_member
            SET role_code = #{roleCode}
            WHERE tenant_id = #{tenantId}
              AND group_id = #{groupId}
              AND member_id = #{memberId}
              AND status = 'ACTIVE'
            """)
  int updateRoleIfActive(
      @Param("tenantId") long tenantId,
      @Param("groupId") long groupId,
      @Param("memberId") long memberId,
      @Param("roleCode") String roleCode);
}
