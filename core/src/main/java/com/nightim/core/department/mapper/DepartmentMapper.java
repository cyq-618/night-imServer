package com.nightim.core.department.mapper;

import com.nightim.core.department.entity.Department;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface DepartmentMapper {

  /** 一次取出租户全部 ACTIVE 部门，由应用层构建树，避免逐层递归查询。 */
  @Select(
      """
            SELECT id, tenant_id, parent_id, name, sort_order, status, created_at, updated_at
            FROM department
            WHERE tenant_id = #{tenantId}
              AND status = 'ACTIVE'
            ORDER BY parent_id, sort_order, id
            """)
  List<Department> selectActiveByTenant(@Param("tenantId") long tenantId);

  /** 按租户与 ID 查询 ACTIVE 部门。 */
  @Select(
      """
            SELECT id, tenant_id, parent_id, name, sort_order, status, created_at, updated_at
            FROM department
            WHERE tenant_id = #{tenantId}
              AND id = #{departmentId}
              AND status = 'ACTIVE'
            """)
  Department selectActiveByTenantAndId(
      @Param("tenantId") long tenantId, @Param("departmentId") long departmentId);
}
