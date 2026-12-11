package com.nightim.connect.ack;

import com.google.common.util.concurrent.ListenableFuture;
import com.nightim.common.proto.ws.v1.AckItem;
import java.util.List;

/**
 * 把客户端 CLIENT_ACK 上报给 Dispatch，用于删除该设备维度的离线副本。 实现必须异步、不阻塞 EventLoop；失败只告警，离线副本留待同步阶段兜底。 返回值是
 * Dispatch 实际删除的离线副本条数；客户端显式请求结果时由帧处理器消费。
 */
public interface AckReporter {

  /** 异步上报一批客户端 ACK，返回 future 携带删除条数。 */
  ListenableFuture<Integer> report(
      long tenantId, long memberId, String deviceId, List<AckItem> items);
}
