package com.nightim.dispatch.push;

import com.nightim.common.event.MessageRecalledEvent;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushMessage;
import com.nightim.common.proto.push.v1.PushResult;
import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.metrics.DispatchPerfMetrics;
import com.nightim.dispatch.metrics.PresenceReadMetrics;
import com.nightim.dispatch.presence.BatchResult;
import com.nightim.dispatch.presence.PresenceRouteLocator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 撤回事件投递：只推在线设备，不写离线副本。离线期间产生的撤回由客户端的 撤回同步补偿接口（afterRecalledAt）补齐，避免在离线缓存里维护撤回状态。 */
public class RecallPushDispatcher {

  private static final Logger log = LoggerFactory.getLogger(RecallPushDispatcher.class);

  private static final int DEDUP_CAPACITY = 100_000;

  private final PresenceRouteLocator routeLocator;
  private final PushClient pushClient;
  private final int maxTargetsPerBatch;
  private final CopyDeduplicator deduplicator;
  private final DispatchProperties.Presence presence;
  private final PresenceReadMetrics metrics;
  private final DispatchPerfMetrics perfMetrics;

  /** 创建默认 V1 读取、非批量且不带指标记录的撤回推送调度器。 */
  public RecallPushDispatcher(
      PresenceRouteLocator routeLocator, PushClient pushClient, DispatchProperties.Push push) {
    this(
        routeLocator,
        pushClient,
        push.maxTargetsPerBatch(),
        new CopyDeduplicator(DEDUP_CAPACITY),
        DispatchProperties.Presence.defaults(),
        PresenceReadMetrics.noop(),
        DispatchPerfMetrics.noop());
  }

  /** 创建带读取模式、批量大小与指标记录的撤回推送调度器（不含 D02 分片/推送专项指标）。 */
  public RecallPushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      DispatchProperties.Push push,
      DispatchProperties.Presence presence,
      PresenceReadMetrics metrics) {
    this(
        routeLocator,
        pushClient,
        push.maxTargetsPerBatch(),
        new CopyDeduplicator(DEDUP_CAPACITY),
        presence,
        metrics,
        DispatchPerfMetrics.noop());
  }

  /** 创建带读取模式、批量大小与完整指标的撤回推送调度器。 */
  public RecallPushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      DispatchProperties.Push push,
      DispatchProperties.Presence presence,
      PresenceReadMetrics metrics,
      DispatchPerfMetrics perfMetrics) {
    this(
        routeLocator,
        pushClient,
        push.maxTargetsPerBatch(),
        new CopyDeduplicator(DEDUP_CAPACITY),
        presence,
        metrics,
        perfMetrics);
  }

  /** 创建带自定义去重集合的撤回推送调度器（测试用）。 */
  RecallPushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      int maxTargetsPerBatch,
      CopyDeduplicator deduplicator) {
    this(
        routeLocator,
        pushClient,
        maxTargetsPerBatch,
        deduplicator,
        DispatchProperties.Presence.defaults(),
        PresenceReadMetrics.noop(),
        DispatchPerfMetrics.noop());
  }

  /** 全量构造器。 */
  RecallPushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      int maxTargetsPerBatch,
      CopyDeduplicator deduplicator,
      DispatchProperties.Presence presence,
      PresenceReadMetrics metrics,
      DispatchPerfMetrics perfMetrics) {
    this.routeLocator = routeLocator;
    this.pushClient = pushClient;
    this.maxTargetsPerBatch = maxTargetsPerBatch;
    this.deduplicator = deduplicator;
    this.presence = presence == null ? DispatchProperties.Presence.defaults() : presence;
    this.metrics = metrics == null ? PresenceReadMetrics.noop() : metrics;
    this.perfMetrics = perfMetrics == null ? DispatchPerfMetrics.noop() : perfMetrics;
  }

  /** 去重后按租户与批量大小分块查询在线路由，按 Connect 节点聚合批量推送，不写离线副本。 */
  public void dispatch(List<MessageRecalledEvent> events) {
    Map<String, List<PushTarget>> byNode = new LinkedHashMap<>();
    try (PresenceReadMetrics.Scope ignored = metrics.withOp("recall")) {
      for (MessageRecalledEvent event : events) {
        if (!deduplicator.markIfNew(event.eventId())) {
          continue;
        }
        long shardStart = System.nanoTime();
        long routeNanos = 0L;
        int onlineDevices = 0;
        PushMessage message = message(event);
        List<Long> memberIds = distinctMemberIds(event.targetMemberIds());
        int chunkSize = presence.batchSize();
        for (int from = 0; from < memberIds.size(); from += chunkSize) {
          List<Long> chunk = memberIds.subList(from, Math.min(from + chunkSize, memberIds.size()));
          metrics.chunk("route", presence.batchEnabled() ? "batch" : "single", chunk.size());
          long routeStart = System.nanoTime();
          BatchResult<PresenceRoute> result = lookupRoutes(event.tenantId(), chunk);
          routeNanos += System.nanoTime() - routeStart;
          if (!result.failedMemberIds().isEmpty()) {
            log.warn(
                "Recall presence lookup failed for members: tenantId={}, failedMembers={}, eventId={}",
                event.tenantId(),
                result.failedMemberIds().size(),
                event.eventId());
          }
          for (Long memberId : chunk) {
            if (result.failedMemberIds().contains(memberId)) {
              continue;
            }
            List<PresenceRoute> routes = result.values().getOrDefault(memberId, List.of());
            if (routes.isEmpty()) {
              metrics.noRoutes();
            }
            for (PresenceRoute route : routes) {
              byNode
                  .computeIfAbsent(route.nodeId(), ignoredNode -> new ArrayList<>())
                  .add(target(event, memberId, route, message));
              onlineDevices++;
            }
          }
        }
        long shardNanos = System.nanoTime() - shardStart;
        perfMetrics.shard("recall", shardNanos, onlineDevices, 0, 0, onlineDevices);
        if (perfMetrics.trace().sampled(event.eventId())) {
          log.info(
              "PERF_TRACE svc=dispatch phase=shard op=recall messageId={} seq={} copyId={} members={} onlineDevices={} routeMs={} shardMs={}",
              event.messageUuid(),
              event.seq(),
              event.eventId(),
              memberIds.size(),
              onlineDevices,
              routeNanos / 1_000_000L,
              shardNanos / 1_000_000L);
        }
      }
      byNode.forEach(this::pushNode);
    }
  }

  /** 按开关选择批量或逐成员查询在线路由；单成员失败只影响该成员，不中断其余成员或事件。 */
  private BatchResult<PresenceRoute> lookupRoutes(long tenantId, List<Long> chunk) {
    if (presence.batchEnabled()) {
      try {
        return routeLocator.findRoutesBatch(tenantId, chunk);
      } catch (RuntimeException e) {
        log.warn(
            "Recall presence batch lookup failed: tenantId={}, members={}, error={}",
            tenantId,
            chunk.size(),
            e.toString());
        return new BatchResult<>(Map.of(), new LinkedHashSet<>(chunk), Set.of());
      }
    }
    Map<Long, List<PresenceRoute>> values = new LinkedHashMap<>();
    Set<Long> failed = new LinkedHashSet<>();
    for (Long memberId : chunk) {
      try {
        values.put(memberId, routeLocator.findRoutes(tenantId, memberId));
      } catch (RuntimeException e) {
        // Presence 读失败只影响本轮实时撤回；补偿接口会兜底。
        failed.add(memberId);
        log.warn(
            "Recall presence lookup failed: tenantId={}, targetMemberId={}, error={}",
            tenantId,
            memberId,
            e.toString());
      }
    }
    return new BatchResult<>(values, failed, Set.of());
  }

  /** 过滤空值与重复成员，保留首次出现顺序。 */
  private static List<Long> distinctMemberIds(List<Long> memberIds) {
    if (memberIds == null || memberIds.isEmpty()) {
      return List.of();
    }
    Set<Long> seen = new LinkedHashSet<>();
    for (Long memberId : memberIds) {
      if (memberId != null) {
        seen.add(memberId);
      }
    }
    return List.copyOf(seen);
  }

  /** 向单个节点分批推送撤回；节点不可用直接跳过，RPC 失败只告警。 */
  private void pushNode(String nodeId, List<PushTarget> targets) {
    if (nodeId == null || nodeId.isBlank() || !pushClient.isConfigured(nodeId)) {
      perfMetrics.pushTarget("recall", "failed", targets.size());
      log.warn(
          "Recall push skipped, Connect node unavailable: nodeId={}, targetCount={}",
          nodeId,
          targets.size());
      return;
    }
    for (int from = 0; from < targets.size(); from += maxTargetsPerBatch) {
      List<PushTarget> chunk =
          targets.subList(from, Math.min(from + maxTargetsPerBatch, targets.size()));
      long start = System.nanoTime();
      try {
        PushBatchResponse response = pushClient.pushBatch(nodeId, chunk);
        countResults(response, chunk);
      } catch (RuntimeException e) {
        perfMetrics.pushTarget("recall", "failed", chunk.size());
        log.warn(
            "Recall PushBatch failed: nodeId={}, targetCount={}, error={}",
            nodeId,
            chunk.size(),
            e.toString());
      } finally {
        metrics.pushBatch(System.nanoTime() - start);
      }
    }
  }

  /** 只统计送达与不可达数量用于调试日志与推送结果计数，不影响推送结果。 */
  private void countResults(PushBatchResponse response, List<PushTarget> targets) {
    List<PushResult> results = response.getResultsList();
    int delivered = 0;
    int notConnected = 0;
    for (int i = 0; i < targets.size(); i++) {
      PushStatus status =
          i < results.size() ? results.get(i).getStatus() : PushStatus.PUSH_STATUS_UNSPECIFIED;
      if (status == PushStatus.DELIVERED) {
        delivered++;
        perfMetrics.pushTarget("recall", "delivered", 1);
      } else if (status == PushStatus.NOT_CONNECTED) {
        notConnected++;
        perfMetrics.pushTarget("recall", "not_connected", 1);
      } else if (status == PushStatus.MISROUTED) {
        notConnected++;
        perfMetrics.pushTarget("recall", "misrouted", 1);
      } else {
        perfMetrics.pushTarget("recall", "failed", 1);
      }
    }
    log.debug(
        "Recall PushBatch summary: targets={}, delivered={}, notConnected={}",
        targets.size(),
        delivered,
        notConnected);
  }

  /** 按撤回事件构造推送消息；字符串字段缺失按空串兜底，避免 protobuf set(null) 抛 NPE。 */
  private static PushMessage message(MessageRecalledEvent event) {
    return PushMessage.newBuilder()
        .setCopyId(nullToEmpty(event.eventId()))
        .setMessageId(nullToEmpty(event.messageUuid()))
        .setConversationId(Long.toString(event.conversationId()))
        .setConversationType(nullToEmpty(event.conversationType()))
        .setSeq(event.seq())
        .setSenderMemberId(event.senderMemberId())
        .setRecalled(true)
        .setRecalledAt(event.recalledAt())
        .setOperatorMemberId(event.operatorMemberId())
        .setServerTimestamp(System.currentTimeMillis())
        .build();
  }

  /** null 字符串归一为空串，避免 protobuf builder 抛空指针。 */
  private static String nullToEmpty(String value) {
    return value == null ? "" : value;
  }

  /** 按成员与在线路由构造推送目标。 */
  private static PushTarget target(
      MessageRecalledEvent event, long targetMemberId, PresenceRoute route, PushMessage message) {
    return PushTarget.newBuilder()
        .setTenantId(event.tenantId())
        .setTargetMemberId(targetMemberId)
        .setDeviceId(route.deviceId())
        .setConnectionId(route.connectionId())
        .setMessage(message)
        .build();
  }
}
