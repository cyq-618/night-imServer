package com.nightim.gateway.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.attachment.dto.DownloadUrlView;
import com.nightim.gateway.attachment.dto.UploadCredentialRequest;
import com.nightim.gateway.attachment.dto.UploadCredentialView;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AttachmentControllerTest {

  private final AttachmentClient client = mock(AttachmentClient.class);
  private final AttachmentController controller = new AttachmentController(client);

  @AfterEach
  void clearContext() {
    AuthContextHolder.clear();
  }

  @Test
  void issuesUploadCredentialWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    UploadCredentialRequest request =
        new UploadCredentialRequest("photo.png", 1024L, "image/png", null);
    UploadCredentialView view =
        new UploadCredentialView("file-1", "https://storage/upload", "image/png", 1000L);
    when(client.createUploadCredential(9L, 3L, request)).thenReturn(view);

    ApiResponse<UploadCredentialView> response = controller.createUploadCredential(request);

    assertThat(response.data()).isEqualTo(view);
    verify(client).createUploadCredential(9L, 3L, request);
  }

  @Test
  void returnsDownloadUrlWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    DownloadUrlView view =
        new DownloadUrlView(
            "file-1", "photo.png", 1024L, "image/png", "https://storage/download", 1000L);
    when(client.downloadUrl(9L, 3L, "file-1")).thenReturn(view);

    ApiResponse<DownloadUrlView> response = controller.downloadUrl("file-1");

    assertThat(response.data()).isEqualTo(view);
    verify(client).downloadUrl(9L, 3L, "file-1");
  }
}
