package com.nightim.gateway.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.read.dto.ReadReceiptReportRequest;
import com.nightim.gateway.read.dto.ReadReceiptReportResult;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ReadReceiptReportControllerTest {

  private final MessageReadReceiptClient client = mock(MessageReadReceiptClient.class);
  private final ReadReceiptReportController controller = new ReadReceiptReportController(client);

  @AfterEach
  void clearContext() {
    AuthContextHolder.clear();
  }

  @Test
  void reportsWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    ReadReceiptReportRequest request =
        new ReadReceiptReportRequest(List.of(new ReadReceiptReportRequest.Item("m-1", 1L)));
    ReadReceiptReportResult result = new ReadReceiptReportResult(1, 1);
    when(client.reportReadReceipts(9L, 3L, 200L, request)).thenReturn(result);

    ApiResponse<ReadReceiptReportResult> response = controller.report(200L, request);

    assertThat(response.data()).isEqualTo(result);
    verify(client).reportReadReceipts(9L, 3L, 200L, request);
  }
}
