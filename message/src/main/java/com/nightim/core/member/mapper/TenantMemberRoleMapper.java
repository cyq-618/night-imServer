package com.nightim.core.member.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.nightim.core.member.entity.TenantMemberRole;
import com.nightim.core.member.mapper.row.MemberRoleRow;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface TenantMemberRoleMapper extends BaseMapper<TenantMemberRole> {

  /** 一次取出该账号在所有租户下的成员角色，避免按成员逐个查询。 */
  @Select(
      """
            SELECT r.member_id, r.role_code
            FROM tenant_member_role r
            JOIN tenant_member m ON m.id = r.member_id AND m.tenant_id = r.tenant_id
            WHERE m.user_id = #{userId}
            ORDER BY r.member_id, r.role_code
            """)
  List<MemberRoleRow> selectRolesByUserId(@Param("userId") long userId);
}
