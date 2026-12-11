package com.nightim.connect.metrics;

import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.connect.netty.ConnectionRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/** Connect 关键指标：连接数、认证结果、发送 ACK 结果、Dispatch 推送结果。 只做计数，不在 EventLoop 上做任何阻塞操作。 */
public class ConnectMetrics {

  private final Counter authSuccess;
  private final Counter authFailure;
  private final Counter connectionRejected;
  private final Counter sendAccepted;
  private final Counter sendRejected;
  private final Counter pushBatches;
  private final Counter pushTargets;
  private final Counter pushDelivered;
  private final Counter pushNotConnected;
  private final Counter pushMisrouted;
  private final Counter readReceiptPublishFailed;

  /** 注册连接数 Gauge 与各结果计数器。 */
  public ConnectMetrics(MeterRegistry registry, ConnectionRegistry connectionRegistry) {
    Gauge.builder("nightim.connect.connections", connectionRegistry, ConnectionRegistry::size)
        .description("当前 WebSocket 连接数")
        .register(registry);
    this.authSuccess =
        Counter.builder("nightim.connect.auth")
            .tag("result", "success")
            .description("AUTH 成功次数")
            .register(registry);
    this.authFailure =
        Counter.builder("nightim.connect.auth")
            .tag("result", "failure")
            .description("AUTH 失败次数")
            .register(registry);
    this.connectionRejected =
        Counter.builder("nightim.connect.connections.rejected")
            .description("因单节点连接上限被拒绝的 TCP 连接数")
            .register(registry);
    this.sendAccepted =
        Counter.builder("nightim.connect.send.ack")
            .tag("result", "accepted")
            .description("SEND_ACK 非错误响应数")
            .register(registry);
    this.sendRejected =
        Counter.builder("nightim.connect.send.ack")
            .tag("result", "rejected")
            .description("SEND_ACK 拒绝/可重试响应数")
            .register(registry);
    this.pushBatches =
        Counter.builder("nightim.connect.push.batches")
            .description("处理的 PushBatch 批次数")
            .register(registry);
    this.pushTargets =
        Counter.builder("nightim.connect.push.targets")
            .description("PushBatch 目标连接数")
            .register(registry);
    this.pushDelivered =
        Counter.builder("nightim.connect.push.results")
            .tag("status", "delivered")
            .description("写入 Channel 的目标数")
            .register(registry);
    this.pushNotConnected =
        Counter.builder("nightim.connect.push.results")
            .tag("status", "not_connected")
            .description("连接不存在或不可写的目标数")
            .register(registry);
    this.pushMisrouted =
        Counter.builder("nightim.connect.push.results")
            .tag("status", "misrouted")
            .description("节点不匹配的目标数")
            .register(registry);
    this.readReceiptPublishFailed =
        Counter.builder("nightim.read_receipt.publish_failed")
            .description("已读事件投递 MQ 失败次数")
            .register(registry);
  }

  /** 累加 AUTH 成功次数。 */
  public void authSucceeded() {
    authSuccess.increment();
  }

  /** 累加 AUTH 失败次数。 */
  public void authFailed() {
    authFailure.increment();
  }

  /** 累加连接被拒次数。 */
  public void connectionRejected() {
    connectionRejected.increment();
  }

  /** 累加发送被接受次数。 */
  public void sendAccepted() {
    sendAccepted.increment();
  }

  /** 累加发送被拒绝次数。 */
  public void sendRejected() {
    sendRejected.increment();
  }

  /** 累加已读事件投递失败次数。 */
  public void readReceiptPublishFailed() {
    readReceiptPublishFailed.increment();
  }

  /** 累加批次数与目标数。 */
  public void pushBatch(int targets) {
    pushBatches.increment();
    pushTargets.increment(targets);
  }

  /** 按推送结果分类累加对应计数。 */
  public void pushResult(PushStatus status) {
    switch (status) {
      case DELIVERED -> pushDelivered.increment();
      case MISROUTED -> pushMisrouted.increment();
      default -> pushNotConnected.increment();
    }
  }
}
