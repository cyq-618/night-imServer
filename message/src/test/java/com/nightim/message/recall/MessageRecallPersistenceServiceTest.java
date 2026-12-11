package com.nightim.message.recall;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.recall.config.RecallProperties;
import com.nightim.message.recall.dto.RecallOutcome;
import com.nightim.message.recall.service.MessageRecallPersistenceService;
import java.time.Duration;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class MessageRecallPersistenceServiceTest {

  private static final long TENANT_ID = 1L;
  private static final long SENDER_ID = 10L;
  private static final long CONVERSATION_ID = 200L;

  private final ImMessageMapper messageMapper = mock(ImMessageMapper.class);
  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final MessageRecallPersistenceService service =
      new MessageRecallPersistenceService(
          messageMapper,
          conversationMapper,
          new RecallProperties(Duration.ofMinutes(2), Duration.ofHours(24)));

  @Test
  void rejectsUnknownMessage() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "missing")).thenReturn(null);

    assertBusinessError(() -> service.recall(TENANT_ID, SENDER_ID, "missing"), 40402);
    verify(messageMapper, never()).markRecalled(anyLong(), anyLong(), anyLong(), any(), any());
  }

  @Test
  void rejectsRecallByNonSenderNonAdmin() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(LocalDateTime.now(), null));
    when(conversationMapper.selectGroupRoleCode(TENANT_ID, CONVERSATION_ID, 99L))
        .thenReturn("MEMBER");

    assertBusinessError(() -> service.recall(TENANT_ID, 99L, "m-1"), 40307);
    verify(messageMapper, never()).markRecalled(anyLong(), anyLong(), anyLong(), any(), any());
  }

  @Test
  void groupAdminRecallsAnotherMembersMessageWithinAdminWindow() {
    // 10 分钟前：已超过发送者 2 分钟窗口，但在群管理 24 小时窗口内。
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(LocalDateTime.now().minusMinutes(10), null));
    when(conversationMapper.selectGroupRoleCode(TENANT_ID, CONVERSATION_ID, 99L))
        .thenReturn("ADMIN");
    when(messageMapper.markRecalled(anyLong(), anyLong(), anyLong(), any(), any())).thenReturn(1);

    RecallOutcome outcome = service.recall(TENANT_ID, 99L, "m-1");

    assertThat(outcome.newlyRecalled()).isTrue();
    assertThat(outcome.operatorMemberId()).isEqualTo(99L);
    assertThat(outcome.senderMemberId()).isEqualTo(SENDER_ID);
  }

  @Test
  void groupOwnerRecallsAnotherMembersMessageWithinAdminWindow() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(LocalDateTime.now().minusHours(12), null));
    when(conversationMapper.selectGroupRoleCode(TENANT_ID, CONVERSATION_ID, 88L))
        .thenReturn("OWNER");
    when(messageMapper.markRecalled(anyLong(), anyLong(), anyLong(), any(), any())).thenReturn(1);

    assertThat(service.recall(TENANT_ID, 88L, "m-1").newlyRecalled()).isTrue();
  }

  @Test
  void rejectsAdminRecallOutsideAdminWindow() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(LocalDateTime.now().minusHours(25), null));
    when(conversationMapper.selectGroupRoleCode(TENANT_ID, CONVERSATION_ID, 99L))
        .thenReturn("ADMIN");

    assertBusinessError(() -> service.recall(TENANT_ID, 99L, "m-1"), 40906);
  }

  @Test
  void adminRepeatedRecallIsIdempotent() {
    LocalDateTime recalledAt = LocalDateTime.now().minusSeconds(10);
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(LocalDateTime.now().minusHours(1), recalledAt));
    when(conversationMapper.selectGroupRoleCode(TENANT_ID, CONVERSATION_ID, 99L))
        .thenReturn("ADMIN");

    RecallOutcome outcome = service.recall(TENANT_ID, 99L, "m-1");

    assertThat(outcome.newlyRecalled()).isFalse();
    assertThat(outcome.operatorMemberId()).isEqualTo(SENDER_ID);
    verify(messageMapper, never()).markRecalled(anyLong(), anyLong(), anyLong(), any(), any());
  }

  @Test
  void singleChatOutsiderCannotRecall() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(LocalDateTime.now(), null));
    when(conversationMapper.selectGroupRoleCode(TENANT_ID, CONVERSATION_ID, 99L)).thenReturn(null);

    assertBusinessError(() -> service.recall(TENANT_ID, 99L, "m-1"), 40307);
  }

  @Test
  void rejectsRecallOutsideWindow() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(LocalDateTime.now().minusMinutes(5), null));

    assertBusinessError(() -> service.recall(TENANT_ID, SENDER_ID, "m-1"), 40906);
  }

  @Test
  void marksMessageRecalledAndReportsNewlyRecalled() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(LocalDateTime.now(), null));
    when(messageMapper.markRecalled(anyLong(), anyLong(), anyLong(), any(), any())).thenReturn(1);

    RecallOutcome outcome = service.recall(TENANT_ID, SENDER_ID, "m-1");

    assertThat(outcome.newlyRecalled()).isTrue();
    assertThat(outcome.messageUuid()).isEqualTo("m-1");
    assertThat(outcome.conversationId()).isEqualTo(CONVERSATION_ID);
    assertThat(outcome.operatorMemberId()).isEqualTo(SENDER_ID);
    assertThat(outcome.recalledAt()).isPositive();
  }

  @Test
  void repeatedRecallIsIdempotentAndKeepsOriginalTime() {
    LocalDateTime recalledAt = LocalDateTime.now().minusSeconds(10);
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(LocalDateTime.now().minusMinutes(5), recalledAt));

    RecallOutcome outcome = service.recall(TENANT_ID, SENDER_ID, "m-1");

    assertThat(outcome.newlyRecalled()).isFalse();
    assertThat(outcome.recalledAt())
        .isEqualTo(recalledAt.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli());
    verify(messageMapper, never()).markRecalled(anyLong(), anyLong(), anyLong(), any(), any());
  }

  @Test
  void concurrentRecallWinsAndDoesNotPublishTwice() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(LocalDateTime.now(), null))
        .thenReturn(message(LocalDateTime.now(), LocalDateTime.now()));
    when(messageMapper.markRecalled(anyLong(), anyLong(), anyLong(), any(), any())).thenReturn(0);

    RecallOutcome outcome = service.recall(TENANT_ID, SENDER_ID, "m-1");

    assertThat(outcome.newlyRecalled()).isFalse();
  }

  @Test
  void conditionalUpdateWithoutRecallStateIsTreatedAsExpired() {
    when(messageMapper.selectByMessageUuid(TENANT_ID, "m-1"))
        .thenReturn(message(LocalDateTime.now(), null))
        .thenReturn(message(LocalDateTime.now(), null));
    when(messageMapper.markRecalled(anyLong(), anyLong(), anyLong(), any(), any())).thenReturn(0);

    assertBusinessError(() -> service.recall(TENANT_ID, SENDER_ID, "m-1"), 40906);
  }

  private static ImMessage message(LocalDateTime createdAt, LocalDateTime recalledAt) {
    ImMessage message = new ImMessage();
    message.setId(101L);
    message.setMessageUuid("m-1");
    message.setTenantId(TENANT_ID);
    message.setConversationId(CONVERSATION_ID);
    message.setSeq(3L);
    message.setSenderMemberId(SENDER_ID);
    message.setCreatedAt(createdAt);
    message.setRecalledAt(recalledAt);
    message.setRecalledByMemberId(recalledAt == null ? null : SENDER_ID);
    return message;
  }

  private static void assertBusinessError(Runnable action, int expectedCode) {
    assertThatThrownBy(action::run)
        .isInstanceOf(BusinessException.class)
        .satisfies(
            ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(expectedCode));
  }
}
