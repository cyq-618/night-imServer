package com.nightim.core.web;

import com.nightim.common.api.ApiResponse;
import com.nightim.core.department.dto.DepartmentNode;
import com.nightim.core.department.dto.DirectoryMemberView;
import com.nightim.core.department.service.DepartmentService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 组织通讯录内部查询接口，供 Gateway 转发客户端请求。 tenantId 由 Gateway 从 access token 解析后传入，客户端无法自行指定；本接口仅部署在内网。 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}")
public class InternalDirectoryController {

  private final DepartmentService departmentService;

  /** 创建通讯录内部接口控制器。 */
  public InternalDirectoryController(DepartmentService departmentService) {
    this.departmentService = departmentService;
  }

  /** 查询租户部门树，父部门停用时子部门提升为根。 */
  @GetMapping("/departments")
  public ApiResponse<List<DepartmentNode>> listDepartments(@PathVariable long tenantId) {
    return ApiResponse.ok(departmentService.getDepartmentTree(tenantId));
  }

  /** 查询部门成员，可选包含子部门。 */
  @GetMapping("/departments/{departmentId}/members")
  public ApiResponse<List<DirectoryMemberView>> listDepartmentMembers(
      @PathVariable long tenantId,
      @PathVariable long departmentId,
      @RequestParam(defaultValue = "false") boolean includeChildren) {
    return ApiResponse.ok(
        departmentService.listDepartmentMembers(tenantId, departmentId, includeChildren));
  }

  /** 通讯录成员检索，支持关键字与部门子树过滤。 */
  @GetMapping("/directory/members")
  public ApiResponse<List<DirectoryMemberView>> searchDirectoryMembers(
      @PathVariable long tenantId,
      @RequestParam(required = false) String keyword,
      @RequestParam(required = false) Long departmentId,
      @RequestParam(defaultValue = "false") boolean includeChildren,
      @RequestParam(defaultValue = "50") int limit) {
    return ApiResponse.ok(
        departmentService.searchDirectoryMembers(
            tenantId, keyword, departmentId, includeChildren, limit));
  }
}
