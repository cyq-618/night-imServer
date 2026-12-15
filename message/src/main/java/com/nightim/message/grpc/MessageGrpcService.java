package com.nightim.message.grpc;

import com.nightim.common.error.BusinessException;
import com.nightim.common.error.CommonErrorCode;
import com.nightim.common.error.ErrorCode;
import com.nightim.common.proto.message.v1.MessageServiceGrpc;
import com.nightim.common.proto.message.v1.SendMessageGrpcRequest;
import com.nightim.common.proto.message.v1.SendMessageGrpcResponse;
import com.nightim.common.proto.ws.v1.AckStatus;
import com.nightim.common.proto.ws.v1.ErrorInfo;
import com.nightim.message.message.dto.MessageType;
import com.nightim.message.message.dto.SendAckStatus;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.dto.SendMessageResult;
import com.nightim.message.message.service.MessageSendService;
import io.grpc.stub.StreamObserver;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Connect 的发送入口。响应始终走业务状态字段：OK/DUPLICATE 原样返回， 业务异常映射为 REJECTED / RETRYABLE，不把可预期失败抛成 gRPC 传输错误。
 */
public class MessageGrpcService extends MessageServiceGrpc.MessageServiceImplBase {

  private static final Logger log = LoggerFactory.getLogger(MessageGrpcService.class);

  private final MessageSendService sendService;
  private final SendMetrics sendMetrics;

  /** 创建发送 gRPC 服务。 */
  public MessageGrpcService(MessageSendService sendService, SendMetrics sendMetrics) {
    this.sendService = sendService;
    this.sendMetrics = sendMetrics;
  }

  /** Connect 发送入口：可预期失败转成 REJECTED/RETRYABLE 响应，不抛成 gRPC 传输错误。 */
  @Override
  public void sendMessage(
      SendMessageGrpcRequest request, StreamObserver<SendMessageGrpcResponse> observer) {
    long start = System.nanoTime();
    try {
      SendMessageResult result = sendService.send(command(request));
      sendMetrics.record(result.status(), elapsed(start));
      observer.onNext(okResponse(result));
      observer.onCompleted();
    } catch (BusinessException e) {
      sendMetrics.record(
          e.errorCode().retryable() ? SendAckStatus.RETRYABLE : SendAckStatus.REJECTED,
          elapsed(start));
      observer.onNext(errorResponse(request, e.errorCode(), e.getMessage()));
      observer.onCompleted();
    } catch (RuntimeException e) {
      sendMetrics.internalError(elapsed(start));
      // 不打印正文与 token；只保留可定位的失败摘要。
      log.warn(
          "SendMessage failed: tenantId={}, conversationId={}, error={}",
          request.getTenantId(),
          request.getConversationId(),
          e.toString());
      observer.onNext(
          errorResponse(
              request, CommonErrorCode.INTERNAL_ERROR, CommonErrorCode.INTERNAL_ERROR.message()));
      observer.onCompleted();
    }
  }

  /** 计算自起点起的纳秒耗时。 */
  private static Duration elapsed(long startNanos) {
    return Duration.ofNanos(System.nanoTime() - startNanos);
  }

  /** 把 gRPC 请求转换为发送命令。 */
  private static SendMessageCommand command(SendMessageGrpcRequest request) {
    return new SendMessageCommand(
        request.getTenantId(),
        request.getSenderMemberId(),
        request.getDeviceId(),
        parseConversationId(request.getConversationId()),
        request.getClientMsgId(),
        mapType(request.getType()),
        request.getText(),
        request.getFileId(),
        request.getClientTimestamp());
  }

  /** conversationId 必须是正整数字符串，否则按非法参数拒绝。 */
  private static long parseConversationId(String conversationId) {
    try {
      long parsed = Long.parseLong(conversationId);
      if (parsed <= 0) {
        throw new NumberFormatException("non-positive");
      }
      return parsed;
    } catch (NumberFormatException e) {
      throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    }
  }

  /** 未定义的消息类型不能落成权威正文，直接按非法参数拒绝。 */
  private static MessageType mapType(com.nightim.common.proto.ws.v1.MessageType type) {
    return switch (type) {
      case TEXT -> MessageType.TEXT;
      case IMAGE -> MessageType.IMAGE;
      case FILE -> MessageType.FILE;
      case VOICE -> MessageType.VOICE;
        // 未定义类型不能落成权威正文。
      default -> throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
    };
  }

  /** 组装成功响应，messageId 可空。 */
  private static SendMessageGrpcResponse okResponse(SendMessageResult result) {
    SendMessageGrpcResponse.Builder builder =
        SendMessageGrpcResponse.newBuilder()
            .setStatus(toProtoStatus(result.status()))
            .setClientMsgId(result.clientMsgId())
            .setConversationId(result.conversationId())
            .setSeq(result.seq())
            .setServerTimestamp(result.serverTimestamp());
    if (result.messageId() != null) {
      builder.setMessageId(result.messageId());
    }
    return builder.build();
  }

  /** 按错误码是否可重试组装失败响应。 */
  private static SendMessageGrpcResponse errorResponse(
      SendMessageGrpcRequest request, ErrorCode errorCode, String message) {
    ErrorInfo error =
        ErrorInfo.newBuilder()
            .setCode(errorCode.code())
            .setMessage(message == null ? errorCode.message() : message)
            .setRetryable(errorCode.retryable())
            .build();
    return SendMessageGrpcResponse.newBuilder()
        .setStatus(errorCode.retryable() ? AckStatus.RETRYABLE : AckStatus.REJECTED)
        .setClientMsgId(request.getClientMsgId())
        .setConversationId(request.getConversationId())
        .setServerTimestamp(System.currentTimeMillis())
        .setError(error)
        .build();
  }

  /** 把内部发送状态映射为协议状态。 */
  private static AckStatus toProtoStatus(SendAckStatus status) {
    return switch (status) {
      case OK -> AckStatus.OK;
      case DUPLICATE -> AckStatus.DUPLICATE;
      case RETRYABLE -> AckStatus.RETRYABLE;
      case REJECTED -> AckStatus.REJECTED;
    };
  }
}
