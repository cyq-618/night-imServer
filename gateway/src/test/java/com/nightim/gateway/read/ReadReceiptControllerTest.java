package com.nightim.gateway.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.read.dto.ReadReceiptView;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ReadReceiptControllerTest {

  private final MessageReadReceiptClient client = mock(MessageReadReceiptClient.class);
  private final ReadReceiptController controller = new ReadReceiptController(client);

  @AfterEach
  void clearContext() {
    AuthContextHolder.clear();
  }

  @Test
  void listsReadReceiptsWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    ReadReceiptView view = new ReadReceiptView(2, List.of("12", "13"));
    when(client.listReadReceipts(9L, 3L, "m-1")).thenReturn(view);

    ApiResponse<ReadReceiptView> response = controller.list("m-1");

    assertThat(response.data()).isEqualTo(view);
    verify(client).listReadReceipts(9L, 3L, "m-1");
  }
}
