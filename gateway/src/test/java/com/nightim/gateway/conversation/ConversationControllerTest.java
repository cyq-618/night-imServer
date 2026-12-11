package com.nightim.gateway.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.api.ApiResponse;
import com.nightim.gateway.auth.AuthContext;
import com.nightim.gateway.auth.AuthContextHolder;
import com.nightim.gateway.conversation.dto.StartSingleConversationRequest;
import com.nightim.gateway.im.CoreImClient;
import com.nightim.gateway.im.dto.ConversationDetailView;
import com.nightim.gateway.im.dto.ConversationSummaryView;
import com.nightim.gateway.read.MessageUnreadClient;
import com.nightim.gateway.read.dto.ConversationReadCursorView;
import com.nightim.gateway.read.dto.ConversationUnreadView;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ConversationControllerTest {

  private final CoreImClient client = mock(CoreImClient.class);
  private final MessageUnreadClient unreadClient = mock(MessageUnreadClient.class);
  private final ConversationController controller =
      new ConversationController(client, unreadClient);

  @AfterEach
  void clearContext() {
    AuthContextHolder.clear();
  }

  @Test
  void startsSingleConversationWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 2L, 3L, "device-1", List.of("MEMBER")));
    ConversationDetailView detail =
        new ConversationDetailView(200L, "SINGLE", null, "Bob", 4L, 2, 0L, null, List.of());
    when(client.startSingleConversation(2L, 3L, 4L)).thenReturn(detail);

    ApiResponse<ConversationDetailView> response =
        controller.startSingle(new StartSingleConversationRequest(4L));

    assertThat(response.data()).isEqualTo(detail);
    verify(client).startSingleConversation(2L, 3L, 4L);
  }

  @Test
  void listsConversationsWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    List<ConversationSummaryView> conversations = List.of();
    when(client.listConversations(9L, 3L)).thenReturn(conversations);
    when(unreadClient.listUnread(9L, 3L)).thenReturn(List.of());

    ApiResponse<List<ConversationSummaryView>> response = controller.list();

    assertThat(response.data()).isEqualTo(conversations);
    verify(client).listConversations(9L, 3L);
  }

  @Test
  void mergesUnreadIntoConversationList() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    ConversationSummaryView conversation =
        new ConversationSummaryView(
            200L, "SINGLE", null, "Bob", 4L, null, 2, 15L, null, null, 0L, false);
    when(client.listConversations(9L, 3L)).thenReturn(List.of(conversation));
    when(unreadClient.listUnread(9L, 3L))
        .thenReturn(List.of(new ConversationUnreadView(200L, 15L, 10L, 5L, true)));

    ApiResponse<List<ConversationSummaryView>> response = controller.list();

    assertThat(response.data())
        .singleElement()
        .satisfies(
            view -> {
              assertThat(view.unreadCount()).isEqualTo(5L);
              assertThat(view.hasUnread()).isTrue();
            });
  }

  @Test
  void marksConversationReadWithTokenIdentity() {
    AuthContextHolder.set(new AuthContext(1L, 9L, 3L, "device-1", List.of("MEMBER")));
    when(unreadClient.markRead(9L, 3L, 200L)).thenReturn(new ConversationReadCursorView(200L, 15L));

    ApiResponse<ConversationReadCursorView> response = controller.markRead(200L);

    assertThat(response.data().lastReadSeq()).isEqualTo(15L);
    verify(unreadClient).markRead(9L, 3L, 200L);
  }
}
