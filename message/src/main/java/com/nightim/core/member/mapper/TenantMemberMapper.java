package com.nightim.core.member.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.nightim.core.member.entity.TenantMember;
import com.nightim.core.member.mapper.row.MembershipRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface TenantMemberMapper extends BaseMapper<TenantMember> {

  /** 按租户与成员 ID 查询成员。 */
  @Select(
      """
            SELECT id, tenant_id, user_id, member_no, display_name, avatar_url, status, joined_at, created_at, updated_at
            FROM tenant_member
            WHERE tenant_id = #{tenantId}
              AND id = #{memberId}
            """)
  TenantMember selectByTenantAndId(
      @Param("tenantId") long tenantId, @Param("memberId") long memberId);

  /** 建群/邀请时批量校验被邀请成员：调用方比对返回条数与去重后的请求条数，即可发现跨租户或非 ACTIVE 成员。 */
  @Select(
      """
            <script>
            SELECT id, tenant_id, user_id, member_no, display_name, avatar_url, status, joined_at, created_at, updated_at
            FROM tenant_member
            WHERE tenant_id = #{tenantId}
              AND status = 'ACTIVE'
              AND id IN
              <foreach collection="memberIds" item="memberId" open="(" separator="," close=")">
                  #{memberId}
              </foreach>
            </script>
            """)
  List<TenantMember> selectActiveByTenantAndIds(
      @Param("tenantId") long tenantId, @Param("memberIds") List<Long> memberIds);

  /** 带原状态条件的状态迁移，避免并发下把 LEFT 等终态覆盖成其他状态。 */
  @Update(
      """
            UPDATE tenant_member
            SET status = #{targetStatus}
            WHERE tenant_id = #{tenantId}
              AND id = #{memberId}
              AND status = #{currentStatus}
            """)
  int updateStatusIfCurrent(
      @Param("tenantId") long tenantId,
      @Param("memberId") long memberId,
      @Param("currentStatus") String currentStatus,
      @Param("targetStatus") String targetStatus);

  /** 登录选择租户用：只返回成员与租户都处于 ACTIVE 的归属关系。 */
  @Select(
      """
            SELECT m.id AS member_id,
                   m.tenant_id,
                   t.tenant_code,
                   t.name AS tenant_name,
                   m.display_name,
                   m.status
            FROM tenant_member m
            JOIN tenant t ON t.id = m.tenant_id
            WHERE m.user_id = #{userId}
              AND m.status = 'ACTIVE'
              AND t.status = 'ACTIVE'
            ORDER BY m.id
            """)
  List<MembershipRow> selectActiveMemberships(@Param("userId") long userId);
}
