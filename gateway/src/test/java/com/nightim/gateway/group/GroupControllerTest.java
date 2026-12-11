package com.nightim.gateway.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.group.dto.CreateGroupRequest;
import com.nightim.gateway.im.CoreImClient;
import com.nightim.gateway.im.dto.GroupDetailView;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class GroupControllerTest {

  private final CoreImClient client = mock(CoreImClient.class);
  private final GroupController controller = new GroupController(client);

  @AfterEach
  void clearContext() {
    AuthContextHolder.clear();
  }

  @Test
  void createGroupUsesTenantAndMemberFromToken() {
    AuthContextHolder.set(new AuthContext(1L, 2L, 3L, "device-1", List.of("MEMBER")));
    GroupDetailView detail = new GroupDetailView(100L, "项目群", 3L, "OWNER", 200L, null, List.of());
    when(client.createGroup(2L, 3L, "项目群", List.of(4L))).thenReturn(detail);

    ApiResponse<GroupDetailView> response =
        controller.create(new CreateGroupRequest("项目群", List.of(4L)));

    assertThat(response.data()).isEqualTo(detail);
    verify(client).createGroup(2L, 3L, "项目群", List.of(4L));
  }

  @Test
  void leaveAndDismissUseTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));

    controller.leave(100L);
    controller.dismiss(100L);

    verify(client).leaveGroup(9L, 3L, 100L);
    verify(client).dismissGroup(9L, 3L, 100L);
  }
}
