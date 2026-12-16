package com.nightim.dispatch.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushResult;
import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.config.PresenceReadMode;
import com.nightim.dispatch.device.DeviceRegistryReader;
import com.nightim.dispatch.metrics.PresenceReadMetrics;
import com.nightim.dispatch.offline.OfflineMessageWriter;
import com.nightim.dispatch.presence.BatchResult;
import com.nightim.dispatch.presence.PresenceRouteLocator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** PushDispatcher 在 V2 + 批量模式下的分块预取、失败隔离、partial 语义与指标记录。 */
class PushDispatcherBatchTest {

  private final BatchLocator locator = new BatchLocator();
  private final BatchRegistry registry = new BatchRegistry();
  private final FakePushClient client = new FakePushClient();
  private final RecordingWriter writer = new RecordingWriter();
  private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
  private final PresenceReadMetrics metrics = new PresenceReadMetrics(meterRegistry);

  @Test
  void batchModeChunksDeduplicatesAndPrefetches() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    locator.routes.put(12L, List.of());
    locator.routes.put(13L, List.of(route(13L, "dev-3", "node-a", "conn-3")));
    registry.devices.put(11L, List.of("dev-1", "dev-offline"));
    registry.devices.put(12L, List.of("dev-2"));
    registry.devices.put(13L, List.of("dev-3"));
    client.configured.add("node-a");

    PushDispatcher.DispatchSummary summary =
        dispatcher().dispatch(List.of(event("copy-1", List.of(11L, 11L, 12L, 13L))));

    assertThat(locator.singleCalls).isZero();
    assertThat(locator.batchCalls).containsExactly(List.of(11L, 12L), List.of(13L));
    assertThat(registry.batchCalls).containsExactly(List.of(11L, 12L), List.of(13L));
    assertThat(summary.noRoutes()).isEqualTo(1);
    assertThat(summary.delivered()).isEqualTo(2);
    assertThat(summary.offlineSaved()).isEqualTo(2);
    assertThat(writer.saved).containsExactly("11/dev-offline", "12/dev-2");
  }

  @Test
  void failedMemberIsNotTreatedAsOffline() {
    locator.failed.add(11L);
    locator.routes.put(12L, List.of());
    registry.devices.put(11L, List.of("dev-1"));
    registry.devices.put(12L, List.of("dev-2"));

    PushDispatcher.DispatchSummary summary =
        dispatcher().dispatch(List.of(event("copy-1", List.of(11L, 12L))));

    assertThat(summary.routeFailures()).isEqualTo(1);
    assertThat(summary.noRoutes()).isEqualTo(1);
    assertThat(summary.registryFailures()).isZero();
    assertThat(registry.batchCalls).containsExactly(List.of(12L));
    assertThat(writer.saved).containsExactly("12/dev-2");
  }

  @Test
  void partialMemberPushesValidRoutesAndSkipsOfflineDiff() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    locator.partial.add(11L);
    registry.devices.put(11L, List.of("dev-1", "dev-maybe-offline"));
    client.configured.add("node-a");

    PushDispatcher.DispatchSummary summary =
        dispatcher().dispatch(List.of(event("copy-1", List.of(11L))));

    assertThat(summary.delivered()).isEqualTo(1);
    assertThat(summary.offlineSaved()).isZero();
    assertThat(summary.noRoutes()).isZero();
    assertThat(registry.batchCalls).isEmpty();
    assertThat(writer.saved).isEmpty();
  }

  @Test
  void partialMemberWithNoValidRoutesIsNotCountedAsCertainOffline() {
    locator.routes.put(11L, List.of());
    locator.partial.add(11L);
    registry.devices.put(11L, List.of("dev-1"));

    PushDispatcher.DispatchSummary summary =
        dispatcher().dispatch(List.of(event("copy-1", List.of(11L))));

    assertThat(summary.noRoutes()).isZero();
    assertThat(summary.offlineSaved()).isZero();
    assertThat(registry.batchCalls).isEmpty();
  }

  @Test
  void registryFailureDoesNotAffectOnlinePush() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    registry.failed.add(11L);
    client.configured.add("node-a");

    PushDispatcher.DispatchSummary summary =
        dispatcher().dispatch(List.of(event("copy-1", List.of(11L))));

    assertThat(summary.delivered()).isEqualTo(1);
    assertThat(summary.registryFailures()).isEqualTo(1);
    assertThat(summary.offlineSaved()).isZero();
  }

  @Test
  void offlineDisabledSkipsBatchRegistry() {
    locator.routes.put(11L, List.of());
    writer.enabled = false;
    registry.devices.put(11L, List.of("dev-1"));

    PushDispatcher.DispatchSummary summary =
        dispatcher().dispatch(List.of(event("copy-1", List.of(11L))));

    assertThat(summary.noRoutes()).isEqualTo(1);
    assertThat(registry.batchCalls).isEmpty();
    assertThat(writer.saved).isEmpty();
  }

  @Test
  void recordsOperationTaggedMetrics() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    locator.routes.put(12L, List.of());
    registry.devices.put(12L, List.of("dev-2"));
    client.configured.add("node-a");

    dispatcher().dispatch(List.of(event("copy-1", List.of(11L, 12L))));

    assertThat(
            meterRegistry
                .find("nightim.dispatch.presence.chunks")
                .tags("op", "message", "target", "route", "mode", "batch")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            meterRegistry
                .find("nightim.dispatch.presence.chunks")
                .tags("op", "message", "target", "device", "mode", "batch")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            meterRegistry
                .find("nightim.dispatch.presence.no_routes")
                .tags("op", "message")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            meterRegistry
                .find("nightim.dispatch.presence.offline")
                .tags("op", "message", "result", "saved")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(
            meterRegistry
                .find("nightim.dispatch.presence.push_batch.duration")
                .tags("op", "message")
                .timer()
                .count())
        .isEqualTo(1L);
  }

  @Test
  void withoutJointReaderUsesLegacyTwoBatchPipelineReadPath() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    registry.devices.put(11L, List.of("dev-1", "dev-offline"));
    client.configured.add("node-a");

    dispatcher().dispatch(List.of(event("copy-fallback", List.of(11L))));

    // 未注入 RedisShardReader（joint-read=false）时回到原有两批 Pipeline 读取：
    // findRoutesBatch + findDevicesBatch，不走联合脚本。
    assertThat(locator.singleCalls).isZero();
    assertThat(locator.batchCalls).containsExactly(List.of(11L));
    assertThat(registry.batchCalls).containsExactly(List.of(11L));
    assertThat(client.calls.get("node-a")).hasSize(1);
  }

  private PushDispatcher dispatcher() {
    DispatchProperties.Push push = new DispatchProperties.Push(100, 1000L);
    DispatchProperties.Presence presence =
        new DispatchProperties.Presence(200, 10, PresenceReadMode.V2, true, 2, 0, List.of());
    return new PushDispatcher(locator, client, registry, writer, push, presence, metrics);
  }

  private static PresenceRoute route(
      long memberId, String deviceId, String nodeId, String connectionId) {
    return new PresenceRoute(1L, memberId, deviceId, nodeId, connectionId, Long.MAX_VALUE);
  }

  private static MessageCreatedEvent event(String copyId, List<Long> targetMemberIds) {
    return new MessageCreatedEvent(
        copyId,
        1L,
        "uuid-1",
        1L,
        200L,
        "GROUP",
        5L,
        10L,
        "dev-origin",
        "cmid-1",
        "TEXT",
        "hello",
        null,
        null,
        0L,
        null,
        null,
        100L,
        200L,
        targetMemberIds.isEmpty() ? 0L : targetMemberIds.get(0),
        targetMemberIds,
        0,
        1);
  }

  private static final class BatchLocator implements PresenceRouteLocator {

    private final Map<Long, List<PresenceRoute>> routes = new LinkedHashMap<>();
    private final Set<Long> failed = new HashSet<>();
    private final Set<Long> partial = new HashSet<>();
    private final List<List<Long>> batchCalls = new ArrayList<>();
    private int singleCalls;

    @Override
    public List<PresenceRoute> findRoutes(long tenantId, long memberId) {
      singleCalls++;
      if (failed.contains(memberId)) {
        throw new IllegalStateException("lookup failed");
      }
      return routes.getOrDefault(memberId, List.of());
    }

    @Override
    public BatchResult<PresenceRoute> findRoutesBatch(long tenantId, List<Long> memberIds) {
      batchCalls.add(List.copyOf(memberIds));
      Map<Long, List<PresenceRoute>> values = new LinkedHashMap<>();
      Set<Long> failures = new LinkedHashSet<>();
      Set<Long> partials = new LinkedHashSet<>();
      for (Long memberId : memberIds) {
        if (failed.contains(memberId)) {
          failures.add(memberId);
          continue;
        }
        values.put(memberId, routes.getOrDefault(memberId, List.of()));
        if (partial.contains(memberId)) {
          partials.add(memberId);
        }
      }
      return new BatchResult<>(values, failures, partials);
    }
  }

  private static final class BatchRegistry implements DeviceRegistryReader {

    private final Map<Long, List<String>> devices = new LinkedHashMap<>();
    private final Set<Long> failed = new HashSet<>();
    private final List<List<Long>> batchCalls = new ArrayList<>();

    @Override
    public List<String> findDevices(long tenantId, long memberId) {
      if (failed.contains(memberId)) {
        throw new IllegalStateException("registry failed");
      }
      return devices.getOrDefault(memberId, List.of());
    }

    @Override
    public BatchResult<String> findDevicesBatch(long tenantId, List<Long> memberIds) {
      batchCalls.add(List.copyOf(memberIds));
      Map<Long, List<String>> values = new LinkedHashMap<>();
      Set<Long> failures = new LinkedHashSet<>();
      for (Long memberId : memberIds) {
        if (failed.contains(memberId)) {
          failures.add(memberId);
          continue;
        }
        values.put(memberId, devices.getOrDefault(memberId, List.of()));
      }
      return new BatchResult<>(values, failures, Set.of());
    }
  }

  private static final class FakePushClient implements PushClient {

    private final Map<String, List<List<PushTarget>>> calls = new LinkedHashMap<>();
    private final Set<String> configured = new HashSet<>();

    @Override
    public boolean isConfigured(String nodeId) {
      return configured.contains(nodeId);
    }

    @Override
    public PushBatchResponse pushBatch(String nodeId, List<PushTarget> targets) {
      calls.computeIfAbsent(nodeId, ignored -> new ArrayList<>()).add(List.copyOf(targets));
      PushBatchResponse.Builder response = PushBatchResponse.newBuilder().setNodeId(nodeId);
      for (PushTarget target : targets) {
        response.addResults(
            PushResult.newBuilder()
                .setDeviceId(target.getDeviceId())
                .setConnectionId(target.getConnectionId())
                .setStatus(PushStatus.DELIVERED));
      }
      return response.build();
    }

    @Override
    public void close() {}
  }

  private static final class RecordingWriter implements OfflineMessageWriter {

    private boolean enabled = true;
    private final List<String> saved = new ArrayList<>();

    @Override
    public boolean enabled() {
      return enabled;
    }

    @Override
    public boolean write(long tenantId, long memberId, String deviceId, OfflineMessage message) {
      saved.add(memberId + "/" + deviceId);
      return true;
    }
  }
}
