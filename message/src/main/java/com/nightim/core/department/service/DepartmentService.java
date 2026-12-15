package com.nightim.core.department.service;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.core.department.dto.DepartmentNode;
import com.nightim.core.department.dto.DepartmentRef;
import com.nightim.core.department.dto.DirectoryMemberView;
import com.nightim.core.department.entity.Department;
import com.nightim.core.department.mapper.DepartmentMapper;
import com.nightim.core.department.mapper.DepartmentMemberMapper;
import com.nightim.core.department.mapper.row.DirectoryMemberRow;
import com.nightim.core.department.mapper.row.MemberDepartmentRow;
import com.nightim.core.error.CoreErrorCode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

@Service
public class DepartmentService {

  private static final int DIRECTORY_DEFAULT_LIMIT = 50;
  private static final int DIRECTORY_MAX_LIMIT = 100;
  private static final int KEYWORD_MAX_LENGTH = 64;
  private static final Comparator<Department> SIBLING_ORDER =
      Comparator.comparingInt(Department::getSortOrder).thenComparing(Department::getId);

  private final DepartmentMapper departmentMapper;
  private final DepartmentMemberMapper departmentMemberMapper;

  /** 创建部门服务。 */
  public DepartmentService(
      DepartmentMapper departmentMapper, DepartmentMemberMapper departmentMemberMapper) {
    this.departmentMapper = departmentMapper;
    this.departmentMemberMapper = departmentMemberMapper;
  }

  /** 构建租户部门树。父部门被停用（不在 ACTIVE 集合中）时子部门提升为根，避免通讯录丢失整棵子树。 */
  public List<DepartmentNode> getDepartmentTree(long tenantId) {
    List<Department> departments = departmentMapper.selectActiveByTenant(tenantId);
    if (departments.isEmpty()) {
      return List.of();
    }
    Map<Long, Department> byId =
        departments.stream().collect(Collectors.toMap(Department::getId, department -> department));
    Map<Long, List<Department>> childrenByParent = new HashMap<>();
    List<Department> roots = new ArrayList<>();
    for (Department department : departments) {
      Long parentId = department.getParentId();
      if (parentId == null || parentId == 0 || !byId.containsKey(parentId)) {
        roots.add(department);
      } else {
        childrenByParent.computeIfAbsent(parentId, key -> new ArrayList<>()).add(department);
      }
    }
    roots.sort(SIBLING_ORDER);
    Set<Long> visited = new HashSet<>();
    return roots.stream().map(root -> toNode(root, childrenByParent, visited)).toList();
  }

  /** 列出部门成员；部门不存在抛 404，includeChildren 时合并整棵子树成员。 */
  public List<DirectoryMemberView> listDepartmentMembers(
      long tenantId, long departmentId, boolean includeChildren) {
    if (departmentMapper.selectActiveByTenantAndId(tenantId, departmentId) == null) {
      throw new BusinessException(CoreErrorCode.DEPARTMENT_NOT_FOUND);
    }
    List<Long> departmentIds =
        includeChildren ? collectDepartmentIds(tenantId, departmentId) : List.of(departmentId);
    return toDirectoryViews(
        tenantId, departmentMemberMapper.selectActiveMembersByDepartments(tenantId, departmentIds));
  }

  /** 通讯录成员检索。keyword 匹配展示名或工号；departmentId 可选，且可按子树过滤。 */
  public List<DirectoryMemberView> searchDirectoryMembers(
      long tenantId, String keyword, Long departmentId, boolean includeChildren, int limit) {
    List<Long> departmentIds = null;
    if (departmentId != null) {
      if (departmentMapper.selectActiveByTenantAndId(tenantId, departmentId) == null) {
        throw new BusinessException(CoreErrorCode.DEPARTMENT_NOT_FOUND);
      }
      departmentIds =
          includeChildren ? collectDepartmentIds(tenantId, departmentId) : List.of(departmentId);
    }
    String normalizedKeyword = normalizeKeyword(keyword);
    List<DirectoryMemberRow> rows =
        departmentMemberMapper.searchActiveMembers(
            tenantId, normalizedKeyword, departmentIds, normalizeLimit(limit));
    return toDirectoryViews(tenantId, rows);
  }

  /** 递归构建部门节点，visited 防环；已访问节点不再展开子级。 */
  private DepartmentNode toNode(
      Department department, Map<Long, List<Department>> childrenByParent, Set<Long> visited) {
    if (!visited.add(department.getId())) {
      return new DepartmentNode(
          department.getId(), department.getName(), department.getSortOrder(), List.of());
    }
    List<DepartmentNode> children =
        childrenByParent.getOrDefault(department.getId(), List.of()).stream()
            .filter(child -> !visited.contains(child.getId()))
            .sorted(SIBLING_ORDER)
            .map(child -> toNode(child, childrenByParent, visited))
            .toList();
    return new DepartmentNode(
        department.getId(), department.getName(), department.getSortOrder(), children);
  }

  /** 广度收集根部门及其所有 ACTIVE 子树部门 ID，已访问节点去重防环。 */
  private List<Long> collectDepartmentIds(long tenantId, long rootDepartmentId) {
    Map<Long, List<Long>> childrenByParent =
        departmentMapper.selectActiveByTenant(tenantId).stream()
            .collect(
                Collectors.groupingBy(
                    Department::getParentId,
                    Collectors.mapping(Department::getId, Collectors.toList())));
    List<Long> result = new ArrayList<>();
    Deque<Long> pending = new ArrayDeque<>();
    Set<Long> visited = new HashSet<>();
    pending.push(rootDepartmentId);
    while (!pending.isEmpty()) {
      Long current = pending.pop();
      if (!visited.add(current)) {
        continue;
      }
      result.add(current);
      childrenByParent.getOrDefault(current, List.of()).forEach(pending::push);
    }
    return result;
  }

  /** 批量回填成员所属部门后转视图；无成员时直接返回空列表。 */
  private List<DirectoryMemberView> toDirectoryViews(long tenantId, List<DirectoryMemberRow> rows) {
    if (rows.isEmpty()) {
      return List.of();
    }
    List<Long> memberIds = rows.stream().map(DirectoryMemberRow::getMemberId).toList();
    Map<Long, List<DepartmentRef>> departmentsByMember =
        departmentMemberMapper.selectDepartmentsByMemberIds(tenantId, memberIds).stream()
            .collect(
                Collectors.groupingBy(
                    MemberDepartmentRow::getMemberId,
                    Collectors.mapping(
                        row -> new DepartmentRef(row.getDepartmentId(), row.getDepartmentName()),
                        Collectors.toList())));
    return rows.stream()
        .map(
            row ->
                new DirectoryMemberView(
                    row.getMemberId(),
                    row.getDisplayName(),
                    row.getAvatarUrl(),
                    row.getMemberNo(),
                    departmentsByMember.getOrDefault(row.getMemberId(), List.of())))
        .toList();
  }

  /** 归一化检索关键词：去空白，空串视为 null，超长抛参数错误。 */
  private static String normalizeKeyword(String keyword) {
    if (keyword == null) {
      return null;
    }
    String trimmed = keyword.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    if (trimmed.length() > KEYWORD_MAX_LENGTH) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
    return trimmed;
  }

  /** 归一化分页条数：小于 1 取默认值，超过上限截断。 */
  private static int normalizeLimit(int limit) {
    if (limit < 1) {
      return DIRECTORY_DEFAULT_LIMIT;
    }
    return Math.min(limit, DIRECTORY_MAX_LIMIT);
  }
}
