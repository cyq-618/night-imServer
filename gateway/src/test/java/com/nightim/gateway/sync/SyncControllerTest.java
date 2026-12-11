package com.nightim.gateway.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.sync.dto.ConversationSyncView;
import com.nightim.gateway.sync.dto.ConversationWatermarkView;
import com.nightim.gateway.sync.dto.OfflineCacheView;
import com.nightim.gateway.sync.dto.RecallItemView;
import com.nightim.gateway.sync.dto.RecallSyncView;
import com.nightim.gateway.sync.dto.SyncMessageView;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SyncControllerTest {

  private final MessageSyncClient client = mock(MessageSyncClient.class);
  private final SyncController controller = new SyncController(client);

  @AfterEach
  void clearContext() {
    AuthContextHolder.clear();
  }

  @Test
  void listsWatermarksWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    List<ConversationWatermarkView> watermarks =
        List.of(new ConversationWatermarkView(200L, "GROUP", 7L));
    when(client.listWatermarks(9L, 3L)).thenReturn(watermarks);

    ApiResponse<List<ConversationWatermarkView>> response = controller.listWatermarks();

    assertThat(response.data()).isEqualTo(watermarks);
    verify(client).listWatermarks(9L, 3L);
  }

  @Test
  void syncsConversationWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    ConversationSyncView view =
        new ConversationSyncView(
            200L,
            "SINGLE",
            8L,
            5L,
            true,
            List.of(
                new SyncMessageView(
                    "m-4", "200", 4L, 3L, "cmid-4", "TEXT", "hi", null, null, 0L, null, null, 1000L,
                    false, null)));
    when(client.syncConversation(9L, 3L, 200L, 3L, 10)).thenReturn(view);

    ApiResponse<ConversationSyncView> response = controller.syncConversation(200L, 3L, 10);

    assertThat(response.data()).isEqualTo(view);
    verify(client).syncConversation(9L, 3L, 200L, 3L, 10);
  }

  @Test
  void readsOfflineCacheWithTokenDevice() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-7", List.of("MEMBER")));
    OfflineCacheView view =
        new OfflineCacheView(
            200L,
            4L,
            false,
            List.of(
                new SyncMessageView(
                    "m-4", "200", 4L, 3L, "cmid-4", "TEXT", "hi", null, null, 0L, null, null, 1000L,
                    false, null)));
    when(client.readOffline(9L, 3L, "device-7", 200L, 0L, null)).thenReturn(view);

    ApiResponse<OfflineCacheView> response = controller.readOffline(200L, 0L, null);

    assertThat(response.data()).isEqualTo(view);
    verify(client).readOffline(9L, 3L, "device-7", 200L, 0L, null);
  }

  @Test
  void listsRecallsWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    RecallSyncView view =
        new RecallSyncView(200L, List.of(new RecallItemView("m-4", 4L, 1000L, 9L)), 999L);
    when(client.listRecalls(9L, 3L, 200L, 500L, 20)).thenReturn(view);

    ApiResponse<RecallSyncView> response = controller.listRecalls(200L, 500L, 20);

    assertThat(response.data()).isEqualTo(view);
    verify(client).listRecalls(9L, 3L, 200L, 500L, 20);
  }
}
