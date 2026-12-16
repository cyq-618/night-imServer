package com.nightim.dispatch.push;

import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushMessage;
import com.nightim.common.proto.push.v1.PushResult;
import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.common.proto.ws.v1.AttachmentRef;
import com.nightim.common.proto.ws.v1.MessageType;
import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.device.DeviceRegistryReader;
import com.nightim.dispatch.metrics.DispatchPerfMetrics;
import com.nightim.dispatch.metrics.PresenceReadMetrics;
import com.nightim.dispatch.offline.OfflineCopy;
import com.nightim.dispatch.offline.OfflineMessageWriter;
import com.nightim.dispatch.presence.BatchResult;
import com.nightim.dispatch.presence.PresenceRouteLocator;
import com.nightim.dispatch.presence.RedisShardReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 投递编排：事件 == 一片目标成员（分片扇出）。先去重并按分片预取路由与设备注册表，再展开在线目标按 Connect 节点聚合，最后把每个节点内不超过上限的目标合并成一次 PushBatch。
 *
 * <p>离线设备（无 Presence 路由）以及实时推送返回 NOT_CONNECTED / 未配置节点 / RPC 失败的目标，写入该设备的离线副本；DELIVERED
 * 不写。这里只决定「怎么送达」：不查群成员表、不重新计算接收范围。旧格式事件只有 targetMemberId 时按单成员兼容处理。
 *
 * <p>批量读取失败或结果不完整的成员不会伪造为离线：失败成员跳过本轮，部分损坏/截断成员只推送确认有效的路由并跳过离线差集。
 */
public class PushDispatcher {

  private static final Logger log = LoggerFactory.getLogger(PushDispatcher.class);

  private static final int DEDUP_CAPACITY = 100_000;

  private final PresenceRouteLocator routeLocator;
  private final PushClient pushClient;
  private final DeviceRegistryReader deviceRegistry;
  private final OfflineMessageWriter offlineWriter;
  private final int maxTargetsPerBatch;
  private final CopyDeduplicator deduplicator;
  private final DispatchProperties.Presence presence;
  private final PresenceReadMetrics metrics;
  private final DispatchPerfMetrics perfMetrics;
  private final RedisShardReader jointReader;

  /** 创建默认 V1 读取、非批量且不带指标记录的投递编排器。 */
  public PushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      DeviceRegistryReader deviceRegistry,
      OfflineMessageWriter offlineWriter,
      DispatchProperties.Push push) {
    this(
        routeLocator,
        pushClient,
        deviceRegistry,
        offlineWriter,
        push.maxTargetsPerBatch(),
        new CopyDeduplicator(DEDUP_CAPACITY),
        DispatchProperties.Presence.defaults(),
        PresenceReadMetrics.noop(),
        DispatchPerfMetrics.noop());
  }

  /** 创建带读取模式、批量大小、影子对照与指标记录的投递编排器（不含 D02 分片/推送专项指标）。 */
  public PushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      DeviceRegistryReader deviceRegistry,
      OfflineMessageWriter offlineWriter,
      DispatchProperties.Push push,
      DispatchProperties.Presence presence,
      PresenceReadMetrics metrics) {
    this(
        routeLocator,
        pushClient,
        deviceRegistry,
        offlineWriter,
        push.maxTargetsPerBatch(),
        new CopyDeduplicator(DEDUP_CAPACITY),
        presence,
        metrics,
        DispatchPerfMetrics.noop());
  }

  /** 创建带读取模式、批量大小、影子对照与完整指标的投递编排器。 */
  public PushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      DeviceRegistryReader deviceRegistry,
      OfflineMessageWriter offlineWriter,
      DispatchProperties.Push push,
      DispatchProperties.Presence presence,
      PresenceReadMetrics metrics,
      DispatchPerfMetrics perfMetrics) {
    this(
        routeLocator,
        pushClient,
        deviceRegistry,
        offlineWriter,
        push.maxTargetsPerBatch(),
        new CopyDeduplicator(DEDUP_CAPACITY),
        presence,
        metrics,
        perfMetrics);
  }

  /** 创建带自定义去重集合的投递编排器（测试用）。 */
  PushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      DeviceRegistryReader deviceRegistry,
      OfflineMessageWriter offlineWriter,
      int maxTargetsPerBatch,
      CopyDeduplicator deduplicator) {
    this(
        routeLocator,
        pushClient,
        deviceRegistry,
        offlineWriter,
        maxTargetsPerBatch,
        deduplicator,
        DispatchProperties.Presence.defaults(),
        PresenceReadMetrics.noop(),
        DispatchPerfMetrics.noop());
  }

  /** 全量构造器。 */
  PushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      DeviceRegistryReader deviceRegistry,
      OfflineMessageWriter offlineWriter,
      int maxTargetsPerBatch,
      CopyDeduplicator deduplicator,
      DispatchProperties.Presence presence,
      PresenceReadMetrics metrics,
      DispatchPerfMetrics perfMetrics) {
    this(
        routeLocator,
        pushClient,
        deviceRegistry,
        offlineWriter,
        maxTargetsPerBatch,
        deduplicator,
        presence,
        metrics,
        perfMetrics,
        null);
  }

  public PushDispatcher(
      PresenceRouteLocator routes,
      PushClient client,
      DeviceRegistryReader registry,
      OfflineMessageWriter writer,
      DispatchProperties.Push push,
      DispatchProperties.Presence presence,
      PresenceReadMetrics metrics,
      DispatchPerfMetrics perfMetrics,
      RedisShardReader jointReader) {
    this(
        routes,
        client,
        registry,
        writer,
        push.maxTargetsPerBatch(),
        new CopyDeduplicator(DEDUP_CAPACITY),
        presence,
        metrics,
        perfMetrics,
        jointReader);
  }

  private PushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      DeviceRegistryReader deviceRegistry,
      OfflineMessageWriter offlineWriter,
      int maxTargetsPerBatch,
      CopyDeduplicator deduplicator,
      DispatchProperties.Presence presence,
      PresenceReadMetrics metrics,
      DispatchPerfMetrics perfMetrics,
      RedisShardReader jointReader) {
    this.jointReader = jointReader;
    this.routeLocator = routeLocator;
    this.pushClient = pushClient;
    this.deviceRegistry = deviceRegistry;
    this.offlineWriter = offlineWriter;
    this.maxTargetsPerBatch = maxTargetsPerBatch;
    this.deduplicator = deduplicator;
    this.presence = presence == null ? DispatchProperties.Presence.defaults() : presence;
    this.metrics = metrics == null ? PresenceReadMetrics.noop() : metrics;
    this.perfMetrics = perfMetrics == null ? DispatchPerfMetrics.noop() : perfMetrics;
  }

  /** 处理一个 MQ 批次：按 copyId 去重、展开片内成员、按块预取路由与设备，最后按 Connect 节点批量推送。 */
  public DispatchSummary dispatch(List<MessageCreatedEvent> events) {
    Counters counters = new Counters();
    Map<String, List<PushTarget>> byNode = new LinkedHashMap<>();
    try (PresenceReadMetrics.Scope ignored = metrics.withOp("message")) {
      List<PendingEvent> pending = new ArrayList<>();
      for (MessageCreatedEvent event : events) {
        if (!deduplicator.markIfNew(event.copyId())) {
          counters.duplicates++;
          continue;
        }
        MessageType type = protoType(event.msgType());
        if (type == null) {
          counters.unsupported++;
          continue;
        }
        List<Long> targetMemberIds = distinctMemberIds(event.effectiveTargetMemberIds());
        if (targetMemberIds.isEmpty()) {
          counters.unsupported++;
          log.warn(
              "MessageCreated event without target members dropped: copyId={}", event.copyId());
          continue;
        }
        pending.add(new PendingEvent(event, message(event, type), targetMemberIds));
      }

      for (PendingEvent item : pending) {
        dispatchEvent(item, byNode, counters);
      }

      for (Map.Entry<String, List<PushTarget>> entry : byNode.entrySet()) {
        pushNode(entry.getKey(), entry.getValue(), counters);
        flushOffline(counters);
      }
    }

    DispatchSummary summary = counters.summary(events.size());
    if (summary.duplicates() > 0
        || summary.noRoutes() > 0
        || summary.routeFailures() > 0
        || summary.unsupported() > 0
        || summary.failed() > 0
        || summary.offlineFailures() > 0
        || summary.registryFailures() > 0) {
      log.debug("Dispatch batch summary: {}", summary);
    }
    return summary;
  }

  /** 按 batch-size 切块预取单个事件的路由与设备注册表，再逐成员构造推送目标。 */
  private void dispatchEvent(
      PendingEvent item, Map<String, List<PushTarget>> byNode, Counters counters) {
    MessageCreatedEvent event = item.event();
    List<Long> memberIds = item.memberIds();
    long shardStart = System.nanoTime();
    long routeNanos = 0L;
    long deviceNanos = 0L;
    long offlineNanos = 0L;
    int onlineDevices = 0;
    int registryDevices = 0;
    int pushTargetsCount = 0;
    int offlineSavedBefore = counters.offlineSaved;
    int offlineFailedBefore = counters.offlineFailures;
    boolean joint =
        jointReader != null
            && presence.batchEnabled()
            && presence.readsV2(event.tenantId())
            && offlineWriter.enabled();
    int chunkSize =
        joint ? Math.min(RedisShardReader.LIMIT, presence.batchSize()) : presence.batchSize();
    OfflineMessage body = null;
    for (int from = 0; from < memberIds.size(); from += chunkSize) {
      List<Long> chunk = memberIds.subList(from, Math.min(from + chunkSize, memberIds.size()));
      metrics.chunk("route", presence.batchEnabled() ? "batch" : "single", chunk.size());
      long routeStart = System.nanoTime();
      RedisShardReader.Snapshot combined = joint ? jointReader.read(event.tenantId(), chunk) : null;
      if (combined != null) {
        routeNanos += System.nanoTime() - routeStart;
        metrics.chunk(
            "device", "batch", chunk.size() - combined.failed().size() - combined.partial().size());
        if (combined.online().isEmpty()
            && combined.devices().isEmpty()
            && combined.failed().isEmpty()
            && combined.partial().isEmpty()
            && combined.deviceErrors().isEmpty()) {
          counters.noRoutes += chunk.size();
          metrics.noRoutes(chunk.size());
          continue;
        }
        for (var registered : combined.devices().values()) registryDevices += registered.size();
      } else {
        var routes = lookupRoutes(event.tenantId(), chunk);
        routeNanos += System.nanoTime() - routeStart;
        if (!routes.failedMemberIds().isEmpty()) {
          log.warn(
              "Presence lookup failed for members: tenantId={}, failedMembers={}, copyId={}",
              event.tenantId(),
              routes.failedMemberIds().size(),
              event.copyId());
        }

        List<Long> offlineCandidates = new ArrayList<>();
        for (Long memberId : chunk) {
          if (routes.failedMemberIds().contains(memberId)) {
            continue;
          }
          if (!routes.partialMemberIds().contains(memberId)) {
            offlineCandidates.add(memberId);
          }
        }
        BatchResult<String> devices = new BatchResult<>(Map.of(), Set.of(), Set.of());
        if (offlineWriter.enabled() && !offlineCandidates.isEmpty()) {
          metrics.chunk(
              "device", presence.batchEnabled() ? "batch" : "single", offlineCandidates.size());
          long deviceStart = System.nanoTime();
          devices = lookupDevices(event.tenantId(), offlineCandidates);
          deviceNanos += System.nanoTime() - deviceStart;
          registryDevices += registryDeviceCount(devices, offlineCandidates);
        }

        combined =
            new RedisShardReader.Snapshot(
                routes.values(),
                devices.values(),
                routes.failedMemberIds(),
                routes.partialMemberIds(),
                devices.failedMemberIds());
      }
      int noRoutes = 0;
      for (Long memberId : chunk) {
        if (combined.failed().contains(memberId)) {
          counters.routeFailures++;
          continue;
        }
        List<PresenceRoute> memberRoutes = combined.online().getOrDefault(memberId, List.of());
        boolean partial = combined.partial().contains(memberId);
        if (memberRoutes.isEmpty() && !partial) {
          noRoutes++;
        }
        if (offlineWriter.enabled() && !partial) {
          if (combined.deviceErrors().contains(memberId)) {
            counters.registryFailures++;
          } else {
            List<String> devices = combined.devices().get(memberId);
            if (devices != null && !devices.isEmpty()) {
              long offlineStart = System.nanoTime();
              Set<String> live = memberRoutes.isEmpty() ? Set.of() : onlineDevices(memberRoutes);
              for (String device : devices) {
                if (device == null || device.isBlank() || live.contains(device)) continue;
                if (body == null) body = offlineMessage(event);
                append(event.tenantId(), memberId, device, body, counters);
              }
              offlineNanos += System.nanoTime() - offlineStart;
            }
          }
        }
        for (PresenceRoute route : memberRoutes) {
          byNode
              .computeIfAbsent(route.nodeId(), ignored -> new ArrayList<>())
              .add(target(event, route, item.message()));
          onlineDevices++;
          pushTargetsCount++;
        }
      }
      if (noRoutes > 0) {
        counters.noRoutes += noRoutes;
        metrics.noRoutes(noRoutes);
      }
      long flushStart = System.nanoTime();
      flushOffline(counters);
      offlineNanos += System.nanoTime() - flushStart;
    }
    long shardNanos = System.nanoTime() - shardStart;
    int offlineWrites =
        (counters.offlineSaved - offlineSavedBefore)
            + (counters.offlineFailures - offlineFailedBefore);
    perfMetrics.shard(
        "message", shardNanos, onlineDevices, registryDevices, offlineWrites, pushTargetsCount);
    if (perfMetrics.trace().sampled(event.copyId())) {
      log.info(
          "PERF_TRACE svc=dispatch phase=shard op=message messageId={} seq={} copyId={} members={}"
              + " onlineDevices={} registryDevices={} offlineWrites={} routeMs={} deviceMs={}"
              + " offlineMs={} shardMs={}",
          event.messageId(),
          event.seq(),
          event.copyId(),
          memberIds.size(),
          onlineDevices,
          registryDevices,
          offlineWrites,
          routeNanos / 1_000_000L,
          deviceNanos / 1_000_000L,
          offlineNanos / 1_000_000L,
          shardNanos / 1_000_000L);
    }
  }

  /** 统计指定成员从注册表返回的设备总数。 */
  private static int registryDeviceCount(BatchResult<String> devices, List<Long> members) {
    int count = 0;
    for (Long memberId : members) {
      if (!devices.failedMemberIds().contains(memberId)) {
        count += devices.values().getOrDefault(memberId, List.of()).size();
      }
    }
    return count;
  }

  /** 按开关选择批量或逐成员查询路由；异常不影响其他块或事件。 */
  private BatchResult<PresenceRoute> lookupRoutes(long tenantId, List<Long> chunk) {
    if (presence.batchEnabled()) {
      try {
        return routeLocator.findRoutesBatch(tenantId, chunk);
      } catch (RuntimeException e) {
        log.warn(
            "Presence batch lookup failed: tenantId={}, members={}, error={}",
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
        failed.add(memberId);
        log.warn(
            "Presence lookup failed: tenantId={}, targetMemberId={}, error={}",
            tenantId,
            memberId,
            e.toString());
      }
    }
    return new BatchResult<>(values, failed, Set.of());
  }

  /** 按开关选择批量或逐成员查询设备注册表；异常不影响在线推送。 */
  private BatchResult<String> lookupDevices(long tenantId, List<Long> chunk) {
    if (presence.batchEnabled()) {
      try {
        return deviceRegistry.findDevicesBatch(tenantId, chunk);
      } catch (RuntimeException e) {
        log.warn(
            "Device registry batch lookup failed: tenantId={}, members={}, error={}",
            tenantId,
            chunk.size(),
            e.toString());
        return new BatchResult<>(Map.of(), new LinkedHashSet<>(chunk), Set.of());
      }
    }
    Map<Long, List<String>> values = new LinkedHashMap<>();
    Set<Long> failed = new LinkedHashSet<>();
    for (Long memberId : chunk) {
      try {
        values.put(memberId, deviceRegistry.findDevices(tenantId, memberId));
      } catch (RuntimeException e) {
        failed.add(memberId);
        log.warn(
            "Device registry lookup failed: tenantId={}, targetMemberId={}, error={}",
            tenantId,
            memberId,
            e.toString());
      }
    }
    return new BatchResult<>(values, failed, Set.of());
  }

  /** 提取在线设备 ID 集合。 */
  private static Set<String> onlineDevices(List<PresenceRoute> routes) {
    Set<String> onlineDevices = new HashSet<>();
    for (PresenceRoute route : routes) {
      onlineDevices.add(route.deviceId());
    }
    return onlineDevices;
  }

  /** 向单个 Connect 节点分批推送；节点未配置或 RPC 失败的目标转为离线副本。 */
  private void pushNode(String nodeId, List<PushTarget> targets, Counters counters) {
    counters.targets += targets.size();
    if (nodeId == null || nodeId.isBlank()) {
      counters.failed += targets.size();
      perfMetrics.pushTarget("message", "failed", targets.size());
      targets.forEach(target -> saveOffline(target, counters));
      log.warn("Presence route without node id dropped: targetCount={}", targets.size());
      return;
    }
    if (!pushClient.isConfigured(nodeId)) {
      counters.failed += targets.size();
      perfMetrics.pushTarget("message", "failed", targets.size());
      targets.forEach(target -> saveOffline(target, counters));
      log.warn(
          "Connect node is not configured, PushBatch skipped: nodeId={}, targetCount={}",
          nodeId,
          targets.size());
      return;
    }
    for (int from = 0; from < targets.size(); from += maxTargetsPerBatch) {
      List<PushTarget> chunk =
          targets.subList(from, Math.min(from + maxTargetsPerBatch, targets.size()));
      PushBatchResponse response;
      long start = System.nanoTime();
      try {
        response = pushClient.pushBatch(nodeId, chunk);
      } catch (RuntimeException e) {
        counters.failed += chunk.size();
        perfMetrics.pushTarget("message", "failed", chunk.size());
        chunk.forEach(target -> saveOffline(target, counters));
        log.warn(
            "PushBatch failed: nodeId={}, targetCount={}, error={}",
            nodeId,
            chunk.size(),
            e.toString());
        continue;
      } finally {
        metrics.pushBatch(System.nanoTime() - start);
      }
      countResults(response, chunk, counters);
    }
  }

  /** Connect 按请求顺序为每个 target 返回一条结果；缺失结果按未送达处理。 */
  private void countResults(
      PushBatchResponse response, List<PushTarget> targets, Counters counters) {
    List<PushResult> results = response.getResultsList();
    for (int i = 0; i < targets.size(); i++) {
      PushTarget target = targets.get(i);
      PushStatus status =
          i < results.size() ? results.get(i).getStatus() : PushStatus.PUSH_STATUS_UNSPECIFIED;
      switch (status) {
        case DELIVERED -> {
          counters.delivered++;
          perfMetrics.pushTarget("message", "delivered", 1);
        }
        case NOT_CONNECTED -> {
          counters.notConnected++;
          perfMetrics.pushTarget("message", "not_connected", 1);
          saveOffline(target, counters);
        }
        case MISROUTED -> {
          counters.misrouted++;
          perfMetrics.pushTarget("message", "misrouted", 1);
          saveOffline(target, counters);
        }
        default -> {
          counters.failed++;
          perfMetrics.pushTarget("message", "failed", 1);
          saveOffline(target, counters);
        }
      }
    }
  }

  /** 把推送目标转为离线副本写入。 */
  private void saveOffline(PushTarget target, Counters counters) {
    if (!offlineWriter.enabled()) return;
    if (counters.lastPush != target.getMessage()) {
      counters.lastPush = target.getMessage();
      counters.lastBody = offlineMessage(counters.lastPush);
    }
    append(
        target.getTenantId(),
        target.getTargetMemberId(),
        target.getDeviceId(),
        counters.lastBody,
        counters);
  }

  /** 按开关写入离线副本并累计结果。 */
  private void append(
      long tenantId, long memberId, String deviceId, OfflineMessage message, Counters counters) {
    if (!offlineWriter.enabled()) {
      return;
    }
    if (offlineWriter.batched()) {
      counters.pending.add(new OfflineCopy(tenantId, memberId, deviceId, message));
      return;
    }
    long writeStart = System.nanoTime();
    boolean saved = offlineWriter.write(tenantId, memberId, deviceId, message);
    perfMetrics.offlineWrite(System.nanoTime() - writeStart);
    if (saved) {
      counters.offlineSaved++;
      metrics.offline("saved");
    } else {
      counters.offlineFailures++;
      metrics.offline("failed");
    }
  }

  /** 只在当前回调内收集，不跨分片、不异步确认；未知写入交给原有同步通道兜底。 */
  private void flushOffline(Counters counters) {
    if (counters.pending.isEmpty()) return;
    long start = System.nanoTime();
    int saved = 0, unknown = 0;
    for (var result : offlineWriter.writeBatch(counters.pending)) {
      if (result == OfflineCopy.Result.SAVED) saved++;
      else if (result == OfflineCopy.Result.UNKNOWN) unknown++;
    }
    int failed = counters.pending.size() - saved;
    counters.offlineSaved += saved;
    counters.offlineFailures += failed;
    if (saved > 0) metrics.offline("saved", saved);
    if (failed > 0) metrics.offline("failed", failed);
    perfMetrics.offlineBatch(System.nanoTime() - start, unknown);
    counters.pending.clear();
  }

  /** 按事件构造推送消息。 */
  private static PushMessage message(MessageCreatedEvent event, MessageType type) {
    PushMessage.Builder builder =
        PushMessage.newBuilder()
            .setCopyId(nullToEmpty(event.copyId()))
            .setMessageId(nullToEmpty(event.messageUuid()))
            .setConversationId(Long.toString(event.conversationId()))
            .setConversationType(nullToEmpty(event.conversationType()))
            .setSeq(event.seq())
            .setSenderMemberId(event.senderMemberId())
            .setClientMsgId(nullToEmpty(event.clientMsgId()))
            .setType(type)
            .setClientTimestamp(event.clientTimestamp())
            .setServerTimestamp(event.serverTimestamp());
    if (event.fileId() != null && !event.fileId().isBlank()) {
      // 附件消息不复制正文，只携带引用；内容由客户端凭 file_id 申请下载 URL。
      builder.setAttachment(
          AttachmentRef.newBuilder()
              .setFileId(event.fileId())
              .setFileName(nullToEmpty(event.fileName()))
              .setFileSize(event.fileSize())
              .setContentType(nullToEmpty(event.contentType()))
              .setChecksum(nullToEmpty(event.checksum()))
              .build());
    } else {
      builder.setText(nullToEmpty(event.text()));
    }
    return builder.build();
  }

  /** 按事件构造离线消息。 */
  private static OfflineMessage offlineMessage(MessageCreatedEvent event) {
    return new OfflineMessage(
        nullToEmpty(event.copyId()),
        nullToEmpty(event.messageUuid()),
        Long.toString(event.conversationId()),
        nullToEmpty(event.conversationType()),
        event.seq(),
        event.senderMemberId(),
        nullToEmpty(event.clientMsgId()),
        nullToEmpty(event.msgType()),
        nullToEmpty(event.text()),
        nullToEmpty(event.fileId()),
        nullToEmpty(event.fileName()),
        event.fileSize(),
        nullToEmpty(event.contentType()),
        nullToEmpty(event.checksum()),
        event.clientTimestamp(),
        event.serverTimestamp());
  }

  /** 按推送消息构造离线消息。 */
  private static OfflineMessage offlineMessage(PushMessage message) {
    AttachmentRef attachment = message.hasAttachment() ? message.getAttachment() : null;
    return new OfflineMessage(
        message.getCopyId(),
        message.getMessageId(),
        message.getConversationId(),
        message.getConversationType(),
        message.getSeq(),
        message.getSenderMemberId(),
        message.getClientMsgId(),
        message.getType().name(),
        message.getText(),
        attachment == null ? "" : attachment.getFileId(),
        attachment == null ? "" : attachment.getFileName(),
        attachment == null ? 0L : attachment.getFileSize(),
        attachment == null ? "" : attachment.getContentType(),
        attachment == null ? "" : attachment.getChecksum(),
        message.getClientTimestamp(),
        message.getServerTimestamp());
  }

  /** 按事件与在线路由构造推送目标。 */
  private static PushTarget target(
      MessageCreatedEvent event, PresenceRoute route, PushMessage message) {
    return PushTarget.newBuilder()
        .setTenantId(event.tenantId())
        .setTargetMemberId(route.memberId())
        .setDeviceId(nullToEmpty(route.deviceId()))
        .setConnectionId(nullToEmpty(route.connectionId()))
        .setMessage(message)
        .build();
  }

  /** 映射消息类型，未知类型返回 null。 */
  private static MessageType protoType(String msgType) {
    if (msgType == null) {
      return null;
    }
    return switch (msgType) {
      case "TEXT" -> MessageType.TEXT;
      case "IMAGE" -> MessageType.IMAGE;
      case "FILE" -> MessageType.FILE;
      case "VOICE" -> MessageType.VOICE;
      default -> null;
    };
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

  /** 空值转为空串。 */
  private static String nullToEmpty(String value) {
    return value == null ? "" : value;
  }

  /** 事件预处理后的待投递项。 */
  private record PendingEvent(
      MessageCreatedEvent event, PushMessage message, List<Long> memberIds) {}

  public record DispatchSummary(
      /** 事件数。 */
      int events,
      /** 去重丢弃数。 */
      int duplicates,
      /** 不支持事件数。 */
      int unsupported,
      /** 无在线路由事件数。 */
      int noRoutes,
      /** 路由查询失败数。 */
      int routeFailures,
      /** 推送目标数。 */
      int targets,
      /** 送达目标数。 */
      int delivered,
      /** 未连接目标数。 */
      int notConnected,
      /** 路由不匹配目标数。 */
      int misrouted,
      /** 推送失败目标数。 */
      int failed,
      /** 离线副本写入成功数。 */
      int offlineSaved,
      /** 离线副本写入失败数。 */
      int offlineFailures,
      /** 设备注册表读取失败数。 */
      int registryFailures) {}

  private static final class Counters {
    private PushMessage lastPush;
    private OfflineMessage lastBody;
    private final List<OfflineCopy> pending = new ArrayList<>();

    private int duplicates;
    private int unsupported;
    private int noRoutes;
    private int routeFailures;
    private int targets;
    private int delivered;
    private int notConnected;
    private int misrouted;
    private int failed;
    private int offlineSaved;
    private int offlineFailures;
    private int registryFailures;

    /** 汇总为批次结果。 */
    private DispatchSummary summary(int events) {
      return new DispatchSummary(
          events,
          duplicates,
          unsupported,
          noRoutes,
          routeFailures,
          targets,
          delivered,
          notConnected,
          misrouted,
          failed,
          offlineSaved,
          offlineFailures,
          registryFailures);
    }
  }
}
