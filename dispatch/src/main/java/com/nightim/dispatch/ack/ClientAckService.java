package com.nightim.dispatch.ack;

import com.nightim.common.proto.push.v1.ClientAckItem;
import com.nightim.common.proto.push.v1.ClientAckReport;
import com.nightim.common.proto.push.v1.ClientAckResponse;
import com.nightim.common.proto.push.v1.ClientAckServiceGrpc;
import com.nightim.dispatch.metrics.DispatchMetrics;
import com.nightim.dispatch.offline.OfflineMessageStore;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 接收 Connect 上报的客户端接收 ACK，删除该设备对应会话已确认的离线副本。 只处理"设备已收到哪些消息"，不写已读表、不推进同步游标； ACK
 * 缺失或删除失败只会让离线副本多留一段时间，不阻塞连接。
 */
public class ClientAckService extends ClientAckServiceGrpc.ClientAckServiceImplBase {

  private static final Logger log = LoggerFactory.getLogger(ClientAckService.class);

  private static final int MAX_ITEMS = 200;

  private final OfflineMessageStore offlineStore;
  private final DispatchMetrics metrics;

  /** 创建客户端 ACK 处理服务。 */
  public ClientAckService(OfflineMessageStore offlineStore, DispatchMetrics metrics) {
    this.offlineStore = offlineStore;
    this.metrics = metrics;
  }

  /** 校验后按会话删除该设备的离线副本；单个会话失败不影响其他会话。 */
  @Override
  public void reportClientAck(ClientAckReport request, StreamObserver<ClientAckResponse> observer) {
    if (request.getTenantId() <= 0
        || request.getMemberId() <= 0
        || request.getDeviceId().isBlank()
        || request.getItemsCount() == 0
        || request.getItemsCount() > MAX_ITEMS) {
      observer.onError(
          Status.INVALID_ARGUMENT
              .withDescription("tenant/member/device 必填，items 数量必须在 1.." + MAX_ITEMS)
              .asRuntimeException());
      return;
    }
    Map<Long, List<Long>> seqsByConversation = new LinkedHashMap<>();
    for (ClientAckItem item : request.getItemsList()) {
      long conversationId = parsePositiveLong(item.getConversationId());
      if (conversationId > 0 && item.getSeq() > 0) {
        seqsByConversation
            .computeIfAbsent(conversationId, ignored -> new ArrayList<>())
            .add(item.getSeq());
      }
    }
    if (seqsByConversation.isEmpty()) {
      observer.onError(
          Status.INVALID_ARGUMENT
              .withDescription("没有有效的 conversation_id/seq")
              .asRuntimeException());
      return;
    }

    long removed = 0;
    metrics.ackRequested(seqsByConversation.values().stream().mapToInt(List::size).sum());
    for (Map.Entry<Long, List<Long>> entry : seqsByConversation.entrySet()) {
      try {
        long removedInConversation =
            offlineStore.delete(
                request.getTenantId(),
                request.getMemberId(),
                request.getDeviceId(),
                entry.getKey(),
                entry.getValue());
        removed += removedInConversation;
        metrics.ackRemoved(removedInConversation);
      } catch (RuntimeException e) {
        // 单个会话删除失败不影响其他会话；离线副本由 TTL 与后续同步兜底。
        metrics.ackFailed();
        log.warn(
            "Offline ack delete failed: tenantId={}, memberId={}, deviceId={}, "
                + "conversationId={}, seqCount={}, error={}",
            request.getTenantId(),
            request.getMemberId(),
            request.getDeviceId(),
            entry.getKey(),
            entry.getValue().size(),
            e.toString());
      }
    }
    observer.onNext(
        ClientAckResponse.newBuilder()
            .setRemoved((int) Math.min(Integer.MAX_VALUE, removed))
            .build());
    observer.onCompleted();
  }

  /** 解析正整数，非法值返回 0 由上层过滤。 */
  private static long parsePositiveLong(String value) {
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException e) {
      return 0L;
    }
  }
}
