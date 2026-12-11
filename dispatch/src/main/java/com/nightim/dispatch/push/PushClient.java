package com.nightim.dispatch.push;

import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushTarget;
import java.util.List;

/** 向单个 Connect 节点批量推送。实现必须保证同一节点的所有目标只发一次 RPC。 */
public interface PushClient extends AutoCloseable {

  /** 该节点是否有可用地址。 */
  boolean isConfigured(String nodeId);

  /** 向单个节点批量推送，失败抛异常由调用方转离线副本。 */
  PushBatchResponse pushBatch(String nodeId, List<PushTarget> targets);

  /** 关闭底层客户端资源。 */
  @Override
  void close();
}
