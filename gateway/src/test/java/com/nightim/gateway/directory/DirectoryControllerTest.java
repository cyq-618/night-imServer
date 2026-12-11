package com.nightim.gateway.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.directory.dto.DepartmentNode;
import com.nightim.gateway.directory.dto.DirectoryMemberView;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class DirectoryControllerTest {

  private final CoreDirectoryClient client = mock(CoreDirectoryClient.class);
  private final DirectoryController controller = new DirectoryController(client);

  @AfterEach
  void clearContext() {
    AuthContextHolder.clear();
  }

  @Test
  void departmentTreeUsesTenantFromToken() {
    AuthContextHolder.set(new AuthContext(1L, 2L, 3L, "device-1", List.of("MEMBER")));
    List<DepartmentNode> tree = List.of(new DepartmentNode(10L, "研发", 1, List.of()));
    when(client.getDepartmentTree(2L)).thenReturn(tree);

    ApiResponse<List<DepartmentNode>> response = controller.departments();

    assertThat(response.data()).isEqualTo(tree);
    verify(client).getDepartmentTree(2L);
  }

  @Test
  void memberSearchPassesFiltersWithTokenTenant() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    List<DirectoryMemberView> members = List.of();
    when(client.searchMembers(9L, "ali", 5L, true, 20)).thenReturn(members);

    ApiResponse<List<DirectoryMemberView>> response = controller.members("ali", 5L, true, 20);

    assertThat(response.data()).isEqualTo(members);
    verify(client).searchMembers(9L, "ali", 5L, true, 20);
  }
}
