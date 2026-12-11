package com.nightim.connect.ack;

import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import com.nightim.common.nacos.GrpcChannelPool;
import com.nightim.common.nacos.NacosServices;
import com.nightim.common.nacos.ServiceInstanceSelector;
import com.nightim.common.proto.push.v1.ClientAckItem;
import com.nightim.common.proto.push.v1.ClientAckReport;
import com.nightim.common.proto.push.v1.ClientAckResponse;
import com.nightim.common.proto.push.v1.ClientAckServiceGrpc;
import com.nightim.common.proto.ws.v1.AckItem;
import com.nightim.connect.config.ConnectProperties;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 通过 gRPC 把 ACK 异步报给 Dispatch。使用 future stub + deadline； 失败只告警，结果帧是否需要回给客户端由帧处理器决定。 */
public class GrpcAckReporter implements AckReporter, AutoCloseable {

  private static final Logger log = LoggerFactory.getLogger(GrpcAckReporter.class);

  private final GrpcChannelPool channels;
  private final long deadlineMs;

  /** 创建 ACK 上报器，通道指向 Dispatch 的发现实例或配置地址。 */
  public GrpcAckReporter(
      ConnectProperties.DispatchGrpc properties, ServiceInstanceSelector selector) {
    this.channels =
        GrpcChannelPool.forGrpc(
            NacosServices.DISPATCH, selector, properties.host(), properties.port());
    this.deadlineMs = properties.deadlineMs();
  }

  /** 异步上报客户端 ACK 给 Dispatch，返回实际删除的离线条数；失败只告警。 */
  @Override
  public ListenableFuture<Integer> report(
      long tenantId, long memberId, String deviceId, List<AckItem> items) {
    if (items.isEmpty()) {
      return Futures.immediateFuture(0);
    }
    ClientAckReport.Builder request =
        ClientAckReport.newBuilder()
            .setTenantId(tenantId)
            .setMemberId(memberId)
            .setDeviceId(deviceId);
    for (AckItem item : items) {
      request.addItems(
          ClientAckItem.newBuilder()
              .setMessageId(item.getMessageId())
              .setConversationId(item.getConversationId())
              .setSeq(item.getSeq()));
    }
    ListenableFuture<ClientAckResponse> call =
        ClientAckServiceGrpc.newFutureStub(channels.channel())
            .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
            .reportClientAck(request.build());
    Futures.addCallback(
        call,
        new FutureCallback<>() {
          /** 成功时按删除条数打调试日志。 */
          @Override
          public void onSuccess(ClientAckResponse result) {
            if (result.getRemoved() > 0) {
              log.debug(
                  "ClientAck reported: tenantId={}, memberId={}, deviceId={}, "
                      + "itemCount={}, removed={}",
                  tenantId,
                  memberId,
                  deviceId,
                  items.size(),
                  result.getRemoved());
            }
          }

          /** 失败只告警，离线副本留待同步阶段覆盖。 */
          @Override
          public void onFailure(Throwable error) {
            // 离线副本删不掉只是多留一段时间，同步阶段会按游标覆盖；不影响连接。
            log.warn(
                "ClientAck report failed: tenantId={}, memberId={}, deviceId={}, "
                    + "itemCount={}, error={}",
                tenantId,
                memberId,
                deviceId,
                items.size(),
                error.toString());
          }
        },
        MoreExecutors.directExecutor());
    return Futures.transform(call, ClientAckResponse::getRemoved, MoreExecutors.directExecutor());
  }

  /** 关闭 gRPC 通道池。 */
  @Override
  public void close() {
    channels.close();
  }
}
