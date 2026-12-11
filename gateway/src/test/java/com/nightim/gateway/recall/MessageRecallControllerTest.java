package com.nightim.gateway.recall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.recall.dto.RecallResultView;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MessageRecallControllerTest {

  private final MessageRecallClient client = mock(MessageRecallClient.class);
  private final MessageRecallController controller = new MessageRecallController(client);

  @AfterEach
  void clearContext() {
    AuthContextHolder.clear();
  }

  @Test
  void recallsWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    RecallResultView result = new RecallResultView("m-1", 200L, 1000L);
    when(client.recall(9L, 3L, "m-1")).thenReturn(result);

    ApiResponse<RecallResultView> response = controller.recall("m-1");

    assertThat(response.data()).isEqualTo(result);
    verify(client).recall(9L, 3L, "m-1");
  }
}
