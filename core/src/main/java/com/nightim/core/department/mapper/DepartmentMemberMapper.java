package com.nightim.core.department.mapper;

import com.nightim.core.department.mapper.row.DirectoryMemberRow;
import com.nightim.core.department.mapper.row.MemberDepartmentRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 通讯录读模型。所有查询强制带 tenant_id，且只返回 ACTIVE 成员。 使用 EXISTS 而非 JOIN，天然去重多部门成员；departmentIds 为 null
 * 表示不按部门过滤。
 */
@Mapper
public interface DepartmentMemberMapper {

  /** 查询指定部门集合下的 ACTIVE 成员。 */
  @Select(
      """
            <script>
            SELECT m.id AS member_id, m.display_name, m.avatar_url, m.member_no
            FROM tenant_member m
            WHERE m.tenant_id = #{tenantId}
              AND m.status = 'ACTIVE'
              AND EXISTS (
                  SELECT 1
                  FROM department_member dm
                  WHERE dm.tenant_id = m.tenant_id
                    AND dm.member_id = m.id
                    AND dm.department_id IN
                    <foreach collection="departmentIds" item="departmentId" open="(" separator="," close=")">
                        #{departmentId}
                    </foreach>
              )
            ORDER BY m.display_name, m.id
            </script>
            """)
  List<DirectoryMemberRow> selectActiveMembersByDepartments(
      @Param("tenantId") long tenantId, @Param("departmentIds") List<Long> departmentIds);

  /** 按关键词与部门过滤检索 ACTIVE 成员，最多返回 limit 条。 */
  @Select(
      """
            <script>
            SELECT m.id AS member_id, m.display_name, m.avatar_url, m.member_no
            FROM tenant_member m
            WHERE m.tenant_id = #{tenantId}
              AND m.status = 'ACTIVE'
              <if test="keyword != null">
                  AND (m.display_name LIKE CONCAT('%', #{keyword}, '%')
                       OR m.member_no LIKE CONCAT('%', #{keyword}, '%'))
              </if>
              <if test="departmentIds != null and departmentIds.size() != 0">
                  AND EXISTS (
                      SELECT 1
                      FROM department_member dm
                      WHERE dm.tenant_id = m.tenant_id
                        AND dm.member_id = m.id
                        AND dm.department_id IN
                        <foreach collection="departmentIds" item="departmentId" open="(" separator="," close=")">
                            #{departmentId}
                        </foreach>
                  )
              </if>
            ORDER BY m.display_name, m.id
            LIMIT #{limit}
            </script>
            """)
  List<DirectoryMemberRow> searchActiveMembers(
      @Param("tenantId") long tenantId,
      @Param("keyword") String keyword,
      @Param("departmentIds") List<Long> departmentIds,
      @Param("limit") int limit);

  /** 批量查询成员所属的 ACTIVE 部门。 */
  @Select(
      """
            <script>
            SELECT dm.member_id, d.id AS department_id, d.name AS department_name
            FROM department_member dm
            JOIN department d ON d.tenant_id = dm.tenant_id AND d.id = dm.department_id
            WHERE dm.tenant_id = #{tenantId}
              AND d.status = 'ACTIVE'
              AND dm.member_id IN
              <foreach collection="memberIds" item="memberId" open="(" separator="," close=")">
                  #{memberId}
              </foreach>
            ORDER BY dm.member_id, d.sort_order, d.id
            </script>
            """)
  List<MemberDepartmentRow> selectDepartmentsByMemberIds(
      @Param("tenantId") long tenantId, @Param("memberIds") List<Long> memberIds);
}
