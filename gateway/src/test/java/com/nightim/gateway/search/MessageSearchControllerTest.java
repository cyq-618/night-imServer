package com.nightim.gateway.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.search.dto.MessageSearchRequest;
import com.nightim.gateway.search.dto.MessageSearchResponse;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MessageSearchControllerTest {

  private final MessageSearchClient client = mock(MessageSearchClient.class);
  private final MessageSearchController controller = new MessageSearchController(client);

  @AfterEach
  void clearContext() {
    AuthContextHolder.clear();
  }

  @Test
  void searchesWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    MessageSearchRequest request =
        new MessageSearchRequest("hello", null, null, null, null, null, null, 20, null);
    MessageSearchResponse result = new MessageSearchResponse(List.of(), null);
    when(client.search(9L, 3L, request)).thenReturn(result);

    ApiResponse<MessageSearchResponse> response = controller.search(request);

    assertThat(response.data()).isEqualTo(result);
    verify(client).search(9L, 3L, request);
  }
}
