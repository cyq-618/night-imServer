package com.nightim.dispatch.metrics;

import com.nightim.dispatch.push.PushDispatcher;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/** 把 PushDispatcher 的批次汇总转成 Prometheus 计数。 只记录投递过程事实，不改变"实时推送尽力而为、同步兜底"的语义。 */
public class PushBatchMetrics {

  private final Counter batches;
  private final Counter events;
  private final Counter duplicates;
  private final Counter unsupported;
  private final Counter noRoutes;
  private final Counter routeFailures;
  private final Counter targets;
  private final Counter delivered;
  private final Counter notConnected;
  private final Counter misrouted;
  private final Counter failed;
  private final Counter offlineSaved;
  private final Counter offlineFailures;
  private final Counter registryFailures;

  /** 创建并注册推送指标。 */
  public PushBatchMetrics(MeterRegistry registry) {
    this.batches = counter(registry, "nightim.dispatch.push.batches", "处理的推送批次数");
    this.events = counter(registry, "nightim.dispatch.push.events", "收到的副本事件数");
    this.duplicates = counter(registry, "nightim.dispatch.push.duplicates", "进程内去重的事件数");
    this.unsupported = counter(registry, "nightim.dispatch.push.unsupported", "不支持的副本事件数");
    this.noRoutes = counter(registry, "nightim.dispatch.push.no_routes", "无在线路由的事件数");
    this.routeFailures = counter(registry, "nightim.dispatch.push.route_failures", "路由查询失败数");
    this.targets = counter(registry, "nightim.dispatch.push.targets", "展开的推送目标数");
    this.delivered =
        taggedCounter(registry, "nightim.dispatch.push.results", "status", "delivered", "推送成功的目标数");
    this.notConnected =
        taggedCounter(
            registry, "nightim.dispatch.push.results", "status", "not_connected", "离线或连接不可用的目标数");
    this.misrouted =
        taggedCounter(
            registry, "nightim.dispatch.push.results", "status", "misrouted", "节点不匹配的目标数");
    this.failed =
        taggedCounter(registry, "nightim.dispatch.push.results", "status", "failed", "推送失败的目标数");
    this.offlineSaved =
        taggedCounter(registry, "nightim.dispatch.offline", "result", "saved", "写入离线副本数");
    this.offlineFailures =
        taggedCounter(registry, "nightim.dispatch.offline", "result", "failed", "离线副本写入失败数");
    this.registryFailures =
        counter(registry, "nightim.dispatch.push.registry_failures", "设备注册表读取失败数");
  }

  /** 把一次批次汇总累加到对应计数器。 */
  public void record(PushDispatcher.DispatchSummary summary) {
    batches.increment();
    events.increment(summary.events());
    duplicates.increment(summary.duplicates());
    unsupported.increment(summary.unsupported());
    noRoutes.increment(summary.noRoutes());
    routeFailures.increment(summary.routeFailures());
    targets.increment(summary.targets());
    delivered.increment(summary.delivered());
    notConnected.increment(summary.notConnected());
    misrouted.increment(summary.misrouted());
    failed.increment(summary.failed());
    offlineSaved.increment(summary.offlineSaved());
    offlineFailures.increment(summary.offlineFailures());
    registryFailures.increment(summary.registryFailures());
  }

  /** 记录一次批次失败。 */
  public void batchFailed() {
    batches.increment();
  }

  /** 创建并注册计数器。 */
  private static Counter counter(MeterRegistry registry, String name, String description) {
    return Counter.builder(name).description(description).register(registry);
  }

  /** 创建带标签的计数器。 */
  private static Counter taggedCounter(
      MeterRegistry registry, String name, String tagKey, String tagValue, String description) {
    return Counter.builder(name).tag(tagKey, tagValue).description(description).register(registry);
  }
}
