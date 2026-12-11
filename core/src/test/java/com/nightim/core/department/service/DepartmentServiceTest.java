package com.nightim.core.department.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.core.department.dto.DepartmentNode;
import com.nightim.core.department.dto.DepartmentRef;
import com.nightim.core.department.dto.DirectoryMemberView;
import com.nightim.core.department.entity.Department;
import com.nightim.core.department.mapper.DepartmentMapper;
import com.nightim.core.department.mapper.DepartmentMemberMapper;
import com.nightim.core.department.mapper.row.DirectoryMemberRow;
import com.nightim.core.department.mapper.row.MemberDepartmentRow;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class DepartmentServiceTest {

  private final DepartmentMapper departmentMapper = mock(DepartmentMapper.class);
  private final DepartmentMemberMapper departmentMemberMapper = mock(DepartmentMemberMapper.class);
  private final DepartmentService service =
      new DepartmentService(departmentMapper, departmentMemberMapper);

  @Test
  void buildsTreeWithOrderedChildrenAndPromotesOrphans() {
    when(departmentMapper.selectActiveByTenant(1L))
        .thenReturn(
            List.of(
                department(10L, 0L, "研发", 1),
                department(12L, 10L, "平台", 2),
                department(11L, 10L, "前端", 1),
                department(13L, 99L, "孤儿", 0)));

    List<DepartmentNode> tree = service.getDepartmentTree(1L);

    assertThat(tree).extracting(DepartmentNode::name).containsExactly("孤儿", "研发");
    assertThat(tree.get(1).children()).extracting(DepartmentNode::name).containsExactly("前端", "平台");
  }

  @Test
  @SuppressWarnings("unchecked")
  void listsDepartmentMembersIncludingDescendants() {
    when(departmentMapper.selectActiveByTenantAndId(1L, 10L))
        .thenReturn(department(10L, 0L, "研发", 1));
    when(departmentMapper.selectActiveByTenant(1L))
        .thenReturn(
            List.of(
                department(10L, 0L, "研发", 1),
                department(11L, 10L, "平台", 1),
                department(12L, 11L, "基础设施", 1),
                department(20L, 0L, "销售", 2)));
    when(departmentMemberMapper.selectActiveMembersByDepartments(eq(1L), anyList()))
        .thenReturn(List.of(memberRow(7L, "Alice", "A001")));
    when(departmentMemberMapper.selectDepartmentsByMemberIds(1L, List.of(7L)))
        .thenReturn(List.of(memberDepartment(7L, 10L, "研发"), memberDepartment(7L, 11L, "平台")));

    List<DirectoryMemberView> members = service.listDepartmentMembers(1L, 10L, true);

    assertThat(members).hasSize(1);
    assertThat(members.get(0).displayName()).isEqualTo("Alice");
    assertThat(members.get(0).departments())
        .extracting(DepartmentRef::name)
        .containsExactly("研发", "平台");
    ArgumentCaptor<List<Long>> departmentIds = ArgumentCaptor.forClass(List.class);
    verify(departmentMemberMapper)
        .selectActiveMembersByDepartments(eq(1L), departmentIds.capture());
    assertThat(departmentIds.getValue()).containsExactlyInAnyOrder(10L, 11L, 12L);
  }

  @Test
  void rejectsUnknownDepartment() {
    when(departmentMapper.selectActiveByTenantAndId(1L, 99L)).thenReturn(null);

    assertThatThrownBy(() -> service.listDepartmentMembers(1L, 99L, false))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40405));
    verifyNoInteractions(departmentMemberMapper);
  }

  @Test
  void normalizesKeywordAndClampsLimit() {
    when(departmentMemberMapper.searchActiveMembers(1L, "alice", null, 100)).thenReturn(List.of());

    assertThat(service.searchDirectoryMembers(1L, "  alice  ", null, false, 1000)).isEmpty();

    verify(departmentMemberMapper).searchActiveMembers(1L, "alice", null, 100);
  }

  @Test
  void blankKeywordBecomesNullAndZeroLimitUsesDefault() {
    when(departmentMemberMapper.searchActiveMembers(1L, null, null, 50)).thenReturn(List.of());

    service.searchDirectoryMembers(1L, "   ", null, false, 0);

    verify(departmentMemberMapper).searchActiveMembers(1L, null, null, 50);
  }

  @Test
  void rejectsOverlongKeyword() {
    assertThatThrownBy(() -> service.searchDirectoryMembers(1L, "x".repeat(65), null, false, 50))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40001));
    verifyNoInteractions(departmentMemberMapper);
  }

  private static Department department(long id, long parentId, String name, int sortOrder) {
    Department department = new Department();
    department.setId(id);
    department.setTenantId(1L);
    department.setParentId(parentId);
    department.setName(name);
    department.setSortOrder(sortOrder);
    department.setStatus("ACTIVE");
    return department;
  }

  private static DirectoryMemberRow memberRow(long memberId, String displayName, String memberNo) {
    DirectoryMemberRow row = new DirectoryMemberRow();
    row.setMemberId(memberId);
    row.setDisplayName(displayName);
    row.setMemberNo(memberNo);
    return row;
  }

  private static MemberDepartmentRow memberDepartment(
      long memberId, long departmentId, String name) {
    MemberDepartmentRow row = new MemberDepartmentRow();
    row.setMemberId(memberId);
    row.setDepartmentId(departmentId);
    row.setDepartmentName(name);
    return row;
  }
}
