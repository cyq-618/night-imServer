package com.nightim.message.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.proto.message.v1.SendMessageGrpcRequest;
import com.nightim.common.proto.message.v1.SendMessageGrpcResponse;
import com.nightim.common.proto.ws.v1.AckStatus;
import com.nightim.common.proto.ws.v1.MessageType;
import com.nightim.message.error.MessageErrorCode;
import com.nightim.message.message.dto.SendAckStatus;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.dto.SendMessageResult;
import com.nightim.message.message.service.MessageSendService;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MessageGrpcServiceTest {

  private final MessageSendService sendService = mock(MessageSendService.class);
  private final SendMetrics sendMetrics = mock(SendMetrics.class);
  private final MessageGrpcService service = new MessageGrpcService(sendService, sendMetrics);

  @Test
  void mapsOkResultBackToCaller() {
    when(sendService.send(any()))
        .thenReturn(new SendMessageResult(SendAckStatus.OK, "cmid-1", "101", "200", 7L, 1234L));
    CapturingObserver observer = new CapturingObserver();

    service.sendMessage(request("200", MessageType.TEXT, "hello"), observer);

    assertThat(observer.completed).isTrue();
    assertThat(observer.value.getStatus()).isEqualTo(AckStatus.OK);
    assertThat(observer.value.getClientMsgId()).isEqualTo("cmid-1");
    assertThat(observer.value.getMessageId()).isEqualTo("101");
    assertThat(observer.value.getConversationId()).isEqualTo("200");
    assertThat(observer.value.getSeq()).isEqualTo(7L);
    assertThat(observer.value.getServerTimestamp()).isEqualTo(1234L);
    assertThat(observer.value.hasError()).isFalse();
  }

  @Test
  void duplicateResultDoesNotCarryMessageIdOrSeq() {
    when(sendService.send(any()))
        .thenReturn(
            new SendMessageResult(SendAckStatus.DUPLICATE, "cmid-1", null, "200", 0L, 1234L));
    CapturingObserver observer = new CapturingObserver();

    service.sendMessage(request("200", MessageType.TEXT, "hello"), observer);

    assertThat(observer.value.getStatus()).isEqualTo(AckStatus.DUPLICATE);
    assertThat(observer.value.getMessageId()).isEmpty();
    assertThat(observer.value.getSeq()).isZero();
  }

  @Test
  void mapsNonRetryableBusinessErrorToRejected() {
    when(sendService.send(any()))
        .thenThrow(new BusinessException(MessageErrorCode.NOT_CONVERSATION_MEMBER));
    CapturingObserver observer = new CapturingObserver();

    service.sendMessage(request("200", MessageType.TEXT, "hello"), observer);

    assertThat(observer.value.getStatus()).isEqualTo(AckStatus.REJECTED);
    assertThat(observer.value.getError().getCode()).isEqualTo(40302);
    assertThat(observer.value.getError().getRetryable()).isFalse();
  }

  @Test
  void mapsRetryableBusinessErrorToRetryable() {
    when(sendService.send(any())).thenThrow(new BusinessException(CommonErrorCode.INTERNAL_ERROR));
    CapturingObserver observer = new CapturingObserver();

    service.sendMessage(request("200", MessageType.TEXT, "hello"), observer);

    assertThat(observer.value.getStatus()).isEqualTo(AckStatus.RETRYABLE);
    assertThat(observer.value.getError().getCode()).isEqualTo(50001);
    assertThat(observer.value.getError().getRetryable()).isTrue();
  }

  @Test
  void mapsUnexpectedFailureToRetryableInternalError() {
    when(sendService.send(any())).thenThrow(new IllegalStateException("boom"));
    CapturingObserver observer = new CapturingObserver();

    service.sendMessage(request("200", MessageType.TEXT, "hello"), observer);

    assertThat(observer.value.getStatus()).isEqualTo(AckStatus.RETRYABLE);
    assertThat(observer.value.getError().getCode()).isEqualTo(50001);
  }

  @Test
  void rejectsInvalidConversationIdWithoutCallingService() {
    CapturingObserver observer = new CapturingObserver();

    service.sendMessage(request("not-a-number", MessageType.TEXT, "hello"), observer);

    assertThat(observer.value.getStatus()).isEqualTo(AckStatus.REJECTED);
    assertThat(observer.value.getError().getCode()).isEqualTo(40001);
    verifyNoInteractions(sendService);
  }

  @Test
  void rejectsUnsupportedMessageTypeWithoutCallingService() {
    CapturingObserver observer = new CapturingObserver();

    service.sendMessage(request("200", MessageType.MESSAGE_TYPE_UNSPECIFIED, "hello"), observer);

    assertThat(observer.value.getStatus()).isEqualTo(AckStatus.REJECTED);
    assertThat(observer.value.getError().getCode()).isEqualTo(40001);
    verifyNoInteractions(sendService);
  }

  @Test
  void mapsAuthenticatedContextIntoCommand() {
    when(sendService.send(any()))
        .thenReturn(new SendMessageResult(SendAckStatus.OK, "cmid-1", "101", "200", 7L, 1234L));
    CapturingObserver observer = new CapturingObserver();

    service.sendMessage(request("200", MessageType.TEXT, "hello"), observer);

    ArgumentCaptor<SendMessageCommand> captor = ArgumentCaptor.forClass(SendMessageCommand.class);
    verify(sendService).send(captor.capture());
    SendMessageCommand command = captor.getValue();
    assertThat(command.tenantId()).isEqualTo(1L);
    assertThat(command.senderMemberId()).isEqualTo(10L);
    assertThat(command.deviceId()).isEqualTo("dev-1");
    assertThat(command.conversationId()).isEqualTo(200L);
    assertThat(command.clientMsgId()).isEqualTo("cmid-1");
    assertThat(command.type()).isEqualTo(com.nightim.message.message.dto.MessageType.TEXT);
    assertThat(command.text()).isEqualTo("hello");
    assertThat(command.fileId()).isEmpty();
    assertThat(command.clientTimestamp()).isEqualTo(123L);
  }

  @Test
  void mapsAttachmentTypeAndFileIdIntoCommand() {
    when(sendService.send(any()))
        .thenReturn(new SendMessageResult(SendAckStatus.OK, "cmid-1", "101", "200", 7L, 1234L));
    CapturingObserver observer = new CapturingObserver();

    service.sendMessage(attachmentRequest("200", MessageType.IMAGE, "file-1"), observer);

    ArgumentCaptor<SendMessageCommand> captor = ArgumentCaptor.forClass(SendMessageCommand.class);
    verify(sendService).send(captor.capture());
    SendMessageCommand command = captor.getValue();
    assertThat(command.type()).isEqualTo(com.nightim.message.message.dto.MessageType.IMAGE);
    assertThat(command.text()).isEmpty();
    assertThat(command.fileId()).isEqualTo("file-1");
    assertThat(observer.value.getStatus()).isEqualTo(AckStatus.OK);
  }

  private static SendMessageGrpcRequest attachmentRequest(
      String conversationId, MessageType type, String fileId) {
    return SendMessageGrpcRequest.newBuilder()
        .setTenantId(1L)
        .setSenderMemberId(10L)
        .setDeviceId("dev-1")
        .setConversationId(conversationId)
        .setClientMsgId("cmid-1")
        .setType(type)
        .setFileId(fileId)
        .setClientTimestamp(123L)
        .build();
  }

  private static SendMessageGrpcRequest request(
      String conversationId, MessageType type, String text) {
    return SendMessageGrpcRequest.newBuilder()
        .setTenantId(1L)
        .setSenderMemberId(10L)
        .setDeviceId("dev-1")
        .setConversationId(conversationId)
        .setClientMsgId("cmid-1")
        .setType(type)
        .setText(text)
        .setClientTimestamp(123L)
        .build();
  }

  private static final class CapturingObserver implements StreamObserver<SendMessageGrpcResponse> {

    private SendMessageGrpcResponse value;
    private Throwable error;
    private boolean completed;

    @Override
    public void onNext(SendMessageGrpcResponse response) {
      this.value = response;
    }

    @Override
    public void onError(Throwable throwable) {
      this.error = throwable;
    }

    @Override
    public void onCompleted() {
      this.completed = true;
    }
  }
}
