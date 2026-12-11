package com.nightim.dispatch.push;

import com.nightim.common.event.MessageRecalledEvent;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushMessage;
import com.nightim.common.proto.push.v1.PushResult;
import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.presence.PresenceRouteLocator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

  /** 创建撤回推送调度器。 */
  public RecallPushDispatcher(
      PresenceRouteLocator routeLocator, PushClient pushClient, DispatchProperties.Push push) {
    this(routeLocator, pushClient, push.maxTargetsPerBatch(), new CopyDeduplicator(DEDUP_CAPACITY));
  }

  /** 创建带自定义去重集合的撤回推送调度器。 */
  RecallPushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      int maxTargetsPerBatch,
      CopyDeduplicator deduplicator) {
    this.routeLocator = routeLocator;
    this.pushClient = pushClient;
    this.maxTargetsPerBatch = maxTargetsPerBatch;
    this.deduplicator = deduplicator;
  }

  /** 去重后逐成员查在线路由，按 Connect 节点聚合批量推送，不写离线副本。 */
  public void dispatch(List<MessageRecalledEvent> events) {
    Map<String, List<PushTarget>> byNode = new LinkedHashMap<>();
    for (MessageRecalledEvent event : events) {
      if (!deduplicator.markIfNew(event.eventId())) {
        continue;
      }
      PushMessage message = message(event);
      for (Long targetMemberId : event.targetMemberIds()) {
        if (targetMemberId == null) {
          continue;
        }
        List<PresenceRoute> routes;
        try {
          routes = routeLocator.findRoutes(event.tenantId(), targetMemberId);
        } catch (RuntimeException e) {
          // Presence 读失败只影响本轮实时撤回；补偿接口会兜底。
          log.warn(
              "Recall presence lookup failed: tenantId={}, targetMemberId={}, error={}",
              event.tenantId(),
              targetMemberId,
              e.toString());
          continue;
        }
        for (PresenceRoute route : routes) {
          byNode
              .computeIfAbsent(route.nodeId(), ignored -> new ArrayList<>())
              .add(target(event, targetMemberId, route, message));
        }
      }
    }
    byNode.forEach(this::pushNode);
  }

  /** 向单个节点分批推送撤回；节点不可用直接跳过，RPC 失败只告警。 */
  private void pushNode(String nodeId, List<PushTarget> targets) {
    if (nodeId == null || nodeId.isBlank() || !pushClient.isConfigured(nodeId)) {
      log.warn(
          "Recall push skipped, Connect node unavailable: nodeId={}, targetCount={}",
          nodeId,
          targets.size());
      return;
    }
    for (int from = 0; from < targets.size(); from += maxTargetsPerBatch) {
      List<PushTarget> chunk =
          targets.subList(from, Math.min(from + maxTargetsPerBatch, targets.size()));
      try {
        PushBatchResponse response = pushClient.pushBatch(nodeId, chunk);
        countResults(response, chunk);
      } catch (RuntimeException e) {
        log.warn(
            "Recall PushBatch failed: nodeId={}, targetCount={}, error={}",
            nodeId,
            chunk.size(),
            e.toString());
      }
    }
  }

  /** 只统计送达与不可达数量用于调试日志，不影响推送结果。 */
  private static void countResults(PushBatchResponse response, List<PushTarget> targets) {
    List<PushResult> results = response.getResultsList();
    int delivered = 0;
    int notConnected = 0;
    for (int i = 0; i < targets.size(); i++) {
      PushStatus status =
          i < results.size() ? results.get(i).getStatus() : PushStatus.PUSH_STATUS_UNSPECIFIED;
      if (status == PushStatus.DELIVERED) {
        delivered++;
      } else if (status == PushStatus.NOT_CONNECTED || status == PushStatus.MISROUTED) {
        notConnected++;
      }
    }
    log.debug(
        "Recall PushBatch summary: targets={}, delivered={}, notConnected={}",
        targets.size(),
        delivered,
        notConnected);
  }

  /** 按撤回事件构造推送消息。 */
  private static PushMessage message(MessageRecalledEvent event) {
    return PushMessage.newBuilder()
        .setCopyId(event.eventId())
        .setMessageId(event.messageUuid())
        .setConversationId(Long.toString(event.conversationId()))
        .setConversationType(event.conversationType())
        .setSeq(event.seq())
        .setSenderMemberId(event.senderMemberId())
        .setRecalled(true)
        .setRecalledAt(event.recalledAt())
        .setOperatorMemberId(event.operatorMemberId())
        .setServerTimestamp(System.currentTimeMillis())
        .build();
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
