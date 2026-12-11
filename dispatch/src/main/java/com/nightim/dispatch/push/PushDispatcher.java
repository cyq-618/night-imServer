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
import com.nightim.dispatch.offline.OfflineMessageWriter;
import com.nightim.dispatch.presence.PresenceRouteLocator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 投递编排：事件 == 一片目标成员（分片扇出）。先展开片内成员，逐成员查全部在线设备， 按 Connect 节点聚合，再把每个节点内不超过上限的目标合并成一次 PushBatch。
 *
 * <p>离线设备（无 Presence 路由）以及实时推送返回 NOT_CONNECTED / 未配置节点 / RPC 失败的目标，写入该设备的离线副本；DELIVERED
 * 不写。这里只决定"怎么送达"： 不查群成员表、不重新计算接收范围。旧格式事件只有 targetMemberId 时按单成员兼容处理。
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

  /** 创建投递编排器。 */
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
        new CopyDeduplicator(DEDUP_CAPACITY));
  }

  /** 创建带自定义去重集合的投递编排器。 */
  PushDispatcher(
      PresenceRouteLocator routeLocator,
      PushClient pushClient,
      DeviceRegistryReader deviceRegistry,
      OfflineMessageWriter offlineWriter,
      int maxTargetsPerBatch,
      CopyDeduplicator deduplicator) {
    this.routeLocator = routeLocator;
    this.pushClient = pushClient;
    this.deviceRegistry = deviceRegistry;
    this.offlineWriter = offlineWriter;
    this.maxTargetsPerBatch = maxTargetsPerBatch;
    this.deduplicator = deduplicator;
  }

  /** 处理一个 MQ 批次：按 copyId 去重、展开片内成员、逐成员路由，最后按 Connect 节点批量推送。 */
  public DispatchSummary dispatch(List<MessageCreatedEvent> events) {
    Counters counters = new Counters();
    Map<String, List<PushTarget>> byNode = new LinkedHashMap<>();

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
      List<Long> targetMemberIds = event.effectiveTargetMemberIds();
      if (targetMemberIds.isEmpty()) {
        counters.unsupported++;
        log.warn("MessageCreated event without target members dropped: copyId={}", event.copyId());
        continue;
      }
      PushMessage message = message(event, type);
      for (Long targetMemberId : targetMemberIds) {
        dispatchMember(event, targetMemberId, message, byNode, counters);
      }
    }

    for (Map.Entry<String, List<PushTarget>> entry : byNode.entrySet()) {
      pushNode(entry.getKey(), entry.getValue(), counters);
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

  /** 处理单个接收成员：查在线设备、为离线设备写副本，并把在线目标按节点收集起来。 */
  private void dispatchMember(
      MessageCreatedEvent event,
      long targetMemberId,
      PushMessage message,
      Map<String, List<PushTarget>> byNode,
      Counters counters) {
    List<PresenceRoute> routes;
    try {
      routes = routeLocator.findRoutes(event.tenantId(), targetMemberId);
    } catch (RuntimeException e) {
      // Presence 读失败只影响本轮实时推送，设备同步水位会兜底。
      counters.routeFailures++;
      log.warn(
          "Presence lookup failed: tenantId={}, targetMemberId={}, error={}",
          event.tenantId(),
          targetMemberId,
          e.toString());
      return;
    }

    Set<String> onlineDevices = new HashSet<>();
    for (PresenceRoute route : routes) {
      onlineDevices.add(route.deviceId());
    }
    saveOfflineForAbsentDevices(event, targetMemberId, onlineDevices, counters);

    if (routes.isEmpty()) {
      counters.noRoutes++;
      return;
    }
    for (PresenceRoute route : routes) {
      byNode
          .computeIfAbsent(route.nodeId(), ignored -> new ArrayList<>())
          .add(target(event, route, message));
    }
  }

  /** 注册表里的设备不在 Presence 路由中，说明当前不在线，直接写离线副本。 注册表只包含最近 30 天认证过的设备；从未连接过的设备由后续同步从权威正文补齐。 */
  private void saveOfflineForAbsentDevices(
      MessageCreatedEvent event,
      long targetMemberId,
      Set<String> onlineDevices,
      Counters counters) {
    if (!offlineWriter.enabled()) {
      return;
    }
    List<String> devices;
    try {
      devices = deviceRegistry.findDevices(event.tenantId(), targetMemberId);
    } catch (RuntimeException e) {
      counters.registryFailures++;
      log.warn(
          "Device registry lookup failed: tenantId={}, targetMemberId={}, error={}",
          event.tenantId(),
          targetMemberId,
          e.toString());
      return;
    }
    for (String deviceId : devices) {
      if (deviceId == null || deviceId.isBlank() || onlineDevices.contains(deviceId)) {
        continue;
      }
      append(event.tenantId(), targetMemberId, deviceId, offlineMessage(event), counters);
    }
  }

  /** 向单个 Connect 节点分批推送；节点未配置或 RPC 失败的目标转为离线副本。 */
  private void pushNode(String nodeId, List<PushTarget> targets, Counters counters) {
    counters.targets += targets.size();
    if (nodeId == null || nodeId.isBlank()) {
      counters.failed += targets.size();
      targets.forEach(target -> saveOffline(target, counters));
      log.warn("Presence route without node id dropped: targetCount={}", targets.size());
      return;
    }
    if (!pushClient.isConfigured(nodeId)) {
      counters.failed += targets.size();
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
      try {
        response = pushClient.pushBatch(nodeId, chunk);
      } catch (RuntimeException e) {
        counters.failed += chunk.size();
        chunk.forEach(target -> saveOffline(target, counters));
        log.warn(
            "PushBatch failed: nodeId={}, targetCount={}, error={}",
            nodeId,
            chunk.size(),
            e.toString());
        continue;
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
        case DELIVERED -> counters.delivered++;
        case NOT_CONNECTED -> {
          counters.notConnected++;
          saveOffline(target, counters);
        }
        case MISROUTED -> {
          counters.misrouted++;
          saveOffline(target, counters);
        }
        default -> {
          counters.failed++;
          saveOffline(target, counters);
        }
      }
    }
  }

  /** 把推送目标转为离线副本写入。 */
  private void saveOffline(PushTarget target, Counters counters) {
    append(
        target.getTenantId(),
        target.getTargetMemberId(),
        target.getDeviceId(),
        offlineMessage(target.getMessage()),
        counters);
  }

  /** 按开关写入离线副本并累计结果。 */
  private void append(
      long tenantId, long memberId, String deviceId, OfflineMessage message, Counters counters) {
    if (!offlineWriter.enabled()) {
      return;
    }
    if (offlineWriter.write(tenantId, memberId, deviceId, message)) {
      counters.offlineSaved++;
    } else {
      counters.offlineFailures++;
    }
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

  /** 空值转为空串。 */
  private static String nullToEmpty(String value) {
    return value == null ? "" : value;
  }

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
