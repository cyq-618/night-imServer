package com.nightim.gateway.directory;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.directory.dto.DepartmentNode;
import com.nightim.gateway.directory.dto.DirectoryMemberView;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 组织通讯录对外接口。租户只能取自 access token 解析出的身份上下文，不接受请求参数指定。 */
@RestController
@RequestMapping("/api/v1/directory")
public class DirectoryController {

  private final CoreDirectoryClient coreDirectoryClient;

  /** 创建通讯录控制器。 */
  public DirectoryController(CoreDirectoryClient coreDirectoryClient) {
    this.coreDirectoryClient = coreDirectoryClient;
  }

  /** 返回当前租户的部门树。 */
  @GetMapping("/departments")
  public ApiResponse<List<DepartmentNode>> departments() {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(coreDirectoryClient.getDepartmentTree(context.tenantId()));
  }

  /** 列出部门成员，可选是否包含子部门。 */
  @GetMapping("/departments/{departmentId}/members")
  public ApiResponse<List<DirectoryMemberView>> departmentMembers(
      @PathVariable long departmentId,
      @RequestParam(defaultValue = "false") boolean includeChildren) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        coreDirectoryClient.listDepartmentMembers(
            context.tenantId(), departmentId, includeChildren));
  }

  /** 按关键词与部门过滤检索成员，limit 由调用方给出默认 50。 */
  @GetMapping("/members")
  public ApiResponse<List<DirectoryMemberView>> members(
      @RequestParam(required = false) String keyword,
      @RequestParam(required = false) Long departmentId,
      @RequestParam(defaultValue = "false") boolean includeChildren,
      @RequestParam(defaultValue = "50") int limit) {
    AuthContext context = AuthContextHolder.require();
    return ApiResponse.ok(
        coreDirectoryClient.searchMembers(
            context.tenantId(), keyword, departmentId, includeChildren, limit));
  }
}
