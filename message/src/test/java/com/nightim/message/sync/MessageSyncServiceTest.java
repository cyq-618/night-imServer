package com.nightim.message.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.error.BusinessException;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import com.nightim.message.conversation.mapper.row.ConversationRow;
import com.nightim.message.conversation.mapper.row.ConversationWatermarkRow;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mapper.ImMessageMapper;
import com.nightim.message.sync.dto.ConversationSyncView;
import com.nightim.message.sync.dto.ConversationWatermarkView;
import com.nightim.message.sync.dto.OfflineCacheView;
import com.nightim.message.sync.offline.OfflineMessageReader;
import java.util.List;
import org.junit.jupiter.api.Test;

class MessageSyncServiceTest {

  private static final long TENANT_ID = 1L;
  private static final long MEMBER_ID = 10L;
  private static final long CONVERSATION_ID = 200L;

  private final ImMessageMapper messageMapper = mock(ImMessageMapper.class);
  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final OfflineMessageReader offlineReader = mock(OfflineMessageReader.class);
  private final MessageSyncService service =
      new MessageSyncService(
          messageMapper,
          conversationMapper,
          new ObjectMapper(),
          new MessageSyncProperties(2, 5, true),
          offlineReader);

  @Test
  void listsWatermarksForMember() {
    when(conversationMapper.selectActiveWatermarksForMember(TENANT_ID, MEMBER_ID))
        .thenReturn(List.of(watermarkRow(200L, "GROUP", 7L), watermarkRow(201L, "SINGLE", null)));

    assertThat(service.listWatermarks(TENANT_ID, MEMBER_ID))
        .containsExactly(
            new ConversationWatermarkView(200L, "GROUP", 7L),
            new ConversationWatermarkView(201L, "SINGLE", 0L));
  }

  @Test
  void syncsVisibleMessagesAndScansToConversationWatermarkWhenPageNotFull() {
    stubActiveConversation(5L);
    when(messageMapper.selectAfterSeq(TENANT_ID, CONVERSATION_ID, 2L, 3))
        .thenReturn(List.of(message(3L, "m-3", "three"), message(4L, "m-4", "four")));

    ConversationSyncView view =
        service.syncConversation(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 2L, null);

    assertThat(view.conversationId()).isEqualTo(CONVERSATION_ID);
    assertThat(view.conversationType()).isEqualTo("SINGLE");
    assertThat(view.conversationLastSeq()).isEqualTo(5L);
    assertThat(view.scannedThroughSeq()).isEqualTo(5L);
    assertThat(view.hasMore()).isFalse();
    assertThat(view.messages()).extracting(message -> message.seq()).containsExactly(3L, 4L);
    assertThat(view.messages())
        .extracting(message -> message.text())
        .containsExactly("three", "four");
    verify(messageMapper).selectAfterSeq(TENANT_ID, CONVERSATION_ID, 2L, 3);
  }

  @Test
  void advancesOnlyToLastReturnedSeqWhenPageIsFull() {
    stubActiveConversation(10L);
    when(messageMapper.selectAfterSeq(TENANT_ID, CONVERSATION_ID, 2L, 3))
        .thenReturn(
            List.of(
                message(3L, "m-3", "three"),
                message(4L, "m-4", "four"),
                message(6L, "m-6", "six")));

    ConversationSyncView view =
        service.syncConversation(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 2L, null);

    assertThat(view.hasMore()).isTrue();
    assertThat(view.scannedThroughSeq()).isEqualTo(4L);
    assertThat(view.conversationLastSeq()).isEqualTo(10L);
    assertThat(view.messages()).extracting(message -> message.seq()).containsExactly(3L, 4L);
  }

  @Test
  void returnsCursorWithoutQueryingWhenAlreadyAtWatermark() {
    stubActiveConversation(5L);

    ConversationSyncView view =
        service.syncConversation(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 5L, 2);

    assertThat(view.messages()).isEmpty();
    assertThat(view.hasMore()).isFalse();
    assertThat(view.scannedThroughSeq()).isEqualTo(5L);
    verify(messageMapper, never()).selectAfterSeq(anyLong(), anyLong(), anyLong(), anyInt());
  }

  @Test
  void rejectsMissingConversation() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID)).thenReturn(null);

    assertBusinessError(
        () -> service.syncConversation(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, null), 40401);
    verifyNoInteractions(messageMapper);
  }

  @Test
  void rejectsNonMemberWithoutQueryingMessages() {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversation(5L));
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(0);

    assertBusinessError(
        () -> service.syncConversation(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, null), 40302);
    verifyNoInteractions(messageMapper);
  }

  @Test
  void rejectsInvalidCursorAndPageSize() {
    stubActiveConversation(5L);

    assertBusinessError(
        () -> service.syncConversation(TENANT_ID, MEMBER_ID, CONVERSATION_ID, -1L, null), 40001);
    assertBusinessError(
        () -> service.syncConversation(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, 0), 40001);
    assertBusinessError(
        () -> service.syncConversation(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, 6), 40001);
    verifyNoInteractions(messageMapper);
  }

  @Test
  void keepsSyncWorkingWhenSinglePayloadIsCorrupt() {
    stubActiveConversation(1L);
    ImMessage corrupt = message(1L, "m-1", null);
    corrupt.setPayloadJson("not-json");
    when(messageMapper.selectAfterSeq(TENANT_ID, CONVERSATION_ID, 0L, 3))
        .thenReturn(List.of(corrupt));

    ConversationSyncView view =
        service.syncConversation(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, null);

    assertThat(view.messages()).hasSize(1);
    assertThat(view.messages().get(0).messageId()).isEqualTo("m-1");
    assertThat(view.messages().get(0).text()).isNull();
    assertThat(view.scannedThroughSeq()).isEqualTo(1L);
  }

  @Test
  void readsOfflineCacheForCurrentDevice() {
    stubActiveConversation(9L);
    when(offlineReader.read(TENANT_ID, MEMBER_ID, "device-1", CONVERSATION_ID, 2L, 3))
        .thenReturn(List.of(offlineMessage(3L, "m-3"), offlineMessage(4L, "m-4")));

    OfflineCacheView view =
        service.readOffline(TENANT_ID, MEMBER_ID, "device-1", CONVERSATION_ID, 2L, null);

    assertThat(view.cachedThroughSeq()).isEqualTo(4L);
    assertThat(view.hasMore()).isFalse();
    assertThat(view.messages()).extracting(message -> message.seq()).containsExactly(3L, 4L);
    assertThat(view.messages().get(0).text()).isEqualTo("offline-3");
    verify(offlineReader).read(TENANT_ID, MEMBER_ID, "device-1", CONVERSATION_ID, 2L, 3);
  }

  @Test
  void offlineReadReturnsEmptyWhenCacheDisabled() {
    MessageSyncService disabled =
        new MessageSyncService(
            messageMapper,
            conversationMapper,
            new ObjectMapper(),
            new MessageSyncProperties(2, 5, false),
            offlineReader);
    stubActiveConversation(9L);

    OfflineCacheView view =
        disabled.readOffline(TENANT_ID, MEMBER_ID, "device-1", CONVERSATION_ID, 0L, null);

    assertThat(view.messages()).isEmpty();
    assertThat(view.cachedThroughSeq()).isZero();
    verify(offlineReader, never())
        .read(anyLong(), anyLong(), anyString(), anyLong(), anyLong(), anyInt());
  }

  @Test
  void offlineReadRejectsBlankDeviceAndNonMember() {
    assertBusinessError(
        () -> service.readOffline(TENANT_ID, MEMBER_ID, " ", CONVERSATION_ID, 0L, null), 40001);

    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversation("SINGLE", 9L));
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(0);

    assertBusinessError(
        () -> service.readOffline(TENANT_ID, MEMBER_ID, "device-1", CONVERSATION_ID, 0L, null),
        40302);
    verifyNoInteractions(offlineReader);
  }

  @Test
  void mapsAttachmentReferenceMetadataInSync() {
    stubActiveConversation(1L);
    ImMessage attachment = message(1L, "m-1", null);
    attachment.setMsgType("IMAGE");
    attachment.setPayloadJson(
        """
                {"fileId":"file-1","fileName":"photo.png","fileSize":1024,
                 "contentType":"image/png","checksum":"sha256-abc"}
                """);
    when(messageMapper.selectAfterSeq(TENANT_ID, CONVERSATION_ID, 0L, 3))
        .thenReturn(List.of(attachment));

    ConversationSyncView view =
        service.syncConversation(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, null);

    assertThat(view.messages()).hasSize(1);
    assertThat(view.messages().get(0).text()).isNull();
    assertThat(view.messages().get(0).fileId()).isEqualTo("file-1");
    assertThat(view.messages().get(0).fileName()).isEqualTo("photo.png");
    assertThat(view.messages().get(0).fileSize()).isEqualTo(1024L);
    assertThat(view.messages().get(0).contentType()).isEqualTo("image/png");
    assertThat(view.messages().get(0).checksum()).isEqualTo("sha256-abc");
  }

  @Test
  void recalledMessageKeepsSeqButHidesTextAndAttachment() {
    stubActiveConversation(1L);
    ImMessage recalled = message(1L, "m-1", "secret");
    recalled.setMsgType("IMAGE");
    recalled.setPayloadJson(
        """
                {"fileId":"file-1","fileName":"photo.png","fileSize":1024,
                 "contentType":"image/png","checksum":"sha256-abc"}
                """);
    recalled.setRecalledAt(java.time.LocalDateTime.of(2026, 1, 2, 3, 4, 5));
    recalled.setRecalledByMemberId(MEMBER_ID);
    when(messageMapper.selectAfterSeq(TENANT_ID, CONVERSATION_ID, 0L, 3))
        .thenReturn(List.of(recalled));

    ConversationSyncView view =
        service.syncConversation(TENANT_ID, MEMBER_ID, CONVERSATION_ID, 0L, null);

    assertThat(view.messages()).hasSize(1);
    assertThat(view.messages().get(0).seq()).isEqualTo(1L);
    assertThat(view.messages().get(0).recalled()).isTrue();
    assertThat(view.messages().get(0).recalledAt()).isPositive();
    assertThat(view.messages().get(0).text()).isNull();
    assertThat(view.messages().get(0).fileId()).isNull();
    assertThat(view.messages().get(0).fileName()).isNull();
    assertThat(view.messages().get(0).checksum()).isNull();
  }

  @Test
  void mapsAttachmentMetadataFromOfflineCache() {
    stubActiveConversation(9L);
    when(offlineReader.read(TENANT_ID, MEMBER_ID, "device-1", CONVERSATION_ID, 0L, 3))
        .thenReturn(
            List.of(
                new OfflineMessage(
                    "copy-1",
                    "m-1",
                    String.valueOf(CONVERSATION_ID),
                    "SINGLE",
                    1L,
                    MEMBER_ID,
                    "cmid-1",
                    "IMAGE",
                    "",
                    "file-1",
                    "photo.png",
                    1024L,
                    "image/png",
                    "sha256-abc",
                    1000L,
                    2000L)));

    OfflineCacheView view =
        service.readOffline(TENANT_ID, MEMBER_ID, "device-1", CONVERSATION_ID, 0L, null);

    assertThat(view.messages()).hasSize(1);
    assertThat(view.messages().get(0).fileId()).isEqualTo("file-1");
    assertThat(view.messages().get(0).fileName()).isEqualTo("photo.png");
    assertThat(view.messages().get(0).fileSize()).isEqualTo(1024L);
    assertThat(view.messages().get(0).contentType()).isEqualTo("image/png");
    assertThat(view.messages().get(0).checksum()).isEqualTo("sha256-abc");
  }

  private void stubActiveConversation(long lastSeq) {
    when(conversationMapper.selectActiveById(TENANT_ID, CONVERSATION_ID))
        .thenReturn(conversation(lastSeq));
    when(conversationMapper.countMember(TENANT_ID, CONVERSATION_ID, MEMBER_ID)).thenReturn(1);
  }

  private static ConversationRow conversation(long lastSeq) {
    return conversation("SINGLE", lastSeq);
  }

  private static ConversationRow conversation(String type, long lastSeq) {
    ConversationRow row = new ConversationRow();
    row.setId(CONVERSATION_ID);
    row.setConversationType(type);
    row.setLastSeq(lastSeq);
    return row;
  }

  private static ConversationWatermarkRow watermarkRow(long id, String type, Long lastSeq) {
    ConversationWatermarkRow row = new ConversationWatermarkRow();
    row.setId(id);
    row.setConversationType(type);
    row.setLastSeq(lastSeq);
    return row;
  }

  private static ImMessage message(long seq, String messageUuid, String text) {
    ImMessage message = new ImMessage();
    message.setId(seq);
    message.setMessageUuid(messageUuid);
    message.setTenantId(TENANT_ID);
    message.setConversationId(CONVERSATION_ID);
    message.setSeq(seq);
    message.setSenderMemberId(MEMBER_ID);
    message.setClientMsgId("cmid-" + seq);
    message.setMsgType("TEXT");
    message.setPayloadJson(text == null ? null : "{\"text\":\"" + text + "\"}");
    return message;
  }

  private static OfflineMessage offlineMessage(long seq, String messageId) {
    return new OfflineMessage(
        "copy-" + seq,
        messageId,
        String.valueOf(CONVERSATION_ID),
        "SINGLE",
        seq,
        MEMBER_ID,
        "cmid-" + seq,
        "TEXT",
        "offline-" + seq,
        "",
        "",
        0L,
        "",
        "",
        1000L,
        2000L);
  }

  private static void assertBusinessError(Runnable action, int expectedCode) {
    assertThatThrownBy(action::run)
        .isInstanceOf(BusinessException.class)
        .satisfies(
            ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(expectedCode));
  }
}
