package com.nightim.dispatch.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.event.MessageCreatedEvent;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushMessage;
import com.nightim.common.proto.push.v1.PushResult;
import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.device.DeviceRegistryReader;
import com.nightim.dispatch.metrics.DispatchMetrics;
import com.nightim.dispatch.offline.DefaultOfflineMessageWriter;
import com.nightim.dispatch.offline.OfflineMessageStore;
import com.nightim.dispatch.offline.OfflineMessageWriter;
import com.nightim.dispatch.presence.PresenceRouteLocator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PushDispatcherTest {

  private final FakeLocator locator = new FakeLocator();
  private final FakePushClient client = new FakePushClient();
  private final FakeDeviceRegistry registry = new FakeDeviceRegistry();
  private final RecordingOfflineStore offlineStore = new RecordingOfflineStore();
  private final DispatchMetrics metrics = new DispatchMetrics();

  @Test
  void aggregatesDevicesByConnectNode() {
    locator.routes.put(
        11L,
        List.of(
            route(11L, "dev-1", "node-a", "conn-1"),
            route(11L, "dev-2", "node-a", "conn-2"),
            route(11L, "dev-3", "node-b", "conn-3")));
    client.configured.addAll(List.of("node-a", "node-b"));

    PushDispatcher.DispatchSummary summary =
        dispatcher(100).dispatch(List.of(event("copy-1", 11L)));

    assertThat(client.calls).containsOnlyKeys("node-a", "node-b");
    assertThat(targets("node-a"))
        .extracting(PushTarget::getDeviceId)
        .containsExactly("dev-1", "dev-2");
    assertThat(targets("node-b")).extracting(PushTarget::getDeviceId).containsExactly("dev-3");
    assertThat(summary.targets()).isEqualTo(3);
    assertThat(summary.delivered()).isEqualTo(3);
    assertThat(summary.noRoutes()).isZero();
    assertThat(summary.offlineSaved()).isZero();
  }

  @Test
  void chunksTargetsPerBatchLimit() {
    locator.routes.put(
        11L,
        List.of(
            route(11L, "dev-1", "node-a", "conn-1"),
            route(11L, "dev-2", "node-a", "conn-2"),
            route(11L, "dev-3", "node-a", "conn-3")));
    client.configured.add("node-a");

    dispatcher(1).dispatch(List.of(event("copy-1", 11L)));

    assertThat(client.calls.get("node-a")).hasSize(3);
  }

  @Test
  void duplicateCopyIdIsPushedOnlyOnce() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    client.configured.add("node-a");
    PushDispatcher dispatcher = dispatcher(100);

    PushDispatcher.DispatchSummary first = dispatcher.dispatch(List.of(event("copy-1", 11L)));
    PushDispatcher.DispatchSummary second = dispatcher.dispatch(List.of(event("copy-1", 11L)));

    assertThat(first.delivered()).isEqualTo(1);
    assertThat(second.duplicates()).isEqualTo(1);
    assertThat(client.calls.get("node-a")).hasSize(1);
  }

  @Test
  void absentDevicesFromRegistryGetOfflineCopy() {
    registry.devices.put(11L, List.of("dev-1", "dev-2"));

    PushDispatcher.DispatchSummary summary =
        dispatcher(100).dispatch(List.of(event("copy-1", 11L)));

    assertThat(summary.noRoutes()).isEqualTo(1);
    assertThat(summary.offlineSaved()).isEqualTo(2);
    assertThat(offlineStore.saved)
        .extracting(SavedOffline::deviceId)
        .containsExactly("dev-1", "dev-2");
    assertThat(client.calls).isEmpty();
  }

  @Test
  void onlineDeviceIsNotOfflineSavedButAbsentDeviceIs() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    registry.devices.put(11L, List.of("dev-1", "dev-offline"));
    client.configured.add("node-a");

    PushDispatcher.DispatchSummary summary =
        dispatcher(100).dispatch(List.of(event("copy-1", 11L)));

    assertThat(summary.delivered()).isEqualTo(1);
    assertThat(summary.offlineSaved()).isEqualTo(1);
    assertThat(offlineStore.saved)
        .singleElement()
        .satisfies(
            saved -> {
              assertThat(saved.deviceId()).isEqualTo("dev-offline");
              assertThat(saved.message().seq()).isEqualTo(5L);
              assertThat(saved.message().text()).isEqualTo("hello");
            });
  }

  @Test
  void notConnectedResultIsOfflineSaved() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    client.configured.add("node-a");
    client.notConnectedDevices.add("dev-1");

    PushDispatcher.DispatchSummary summary =
        dispatcher(100).dispatch(List.of(event("copy-1", 11L)));

    assertThat(summary.notConnected()).isEqualTo(1);
    assertThat(summary.delivered()).isZero();
    assertThat(summary.offlineSaved()).isEqualTo(1);
    assertThat(offlineStore.saved).extracting(SavedOffline::deviceId).containsExactly("dev-1");
  }

  @Test
  void unknownConnectNodeIsCountedAsFailedAndOfflineSaved() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-x", "conn-1")));

    PushDispatcher.DispatchSummary summary =
        dispatcher(100).dispatch(List.of(event("copy-1", 11L)));

    assertThat(summary.failed()).isEqualTo(1);
    assertThat(summary.delivered()).isZero();
    assertThat(summary.offlineSaved()).isEqualTo(1);
    assertThat(client.calls).isEmpty();
  }

  @Test
  void pushBatchFailureFallsBackToOffline() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    client.configured.add("node-a");
    client.failingNodes.add("node-a");

    PushDispatcher.DispatchSummary summary =
        dispatcher(100).dispatch(List.of(event("copy-1", 11L)));

    assertThat(summary.failed()).isEqualTo(1);
    assertThat(summary.offlineSaved()).isEqualTo(1);
  }

  @Test
  void offlineDisabledSkipsRegistryAndStore() {
    registry.devices.put(11L, List.of("dev-1"));

    PushDispatcher.DispatchSummary summary =
        dispatcher(100, false).dispatch(List.of(event("copy-1", 11L)));

    assertThat(summary.noRoutes()).isEqualTo(1);
    assertThat(summary.offlineSaved()).isZero();
    assertThat(offlineStore.saved).isEmpty();
    assertThat(registry.lookups).isZero();
  }

  @Test
  void registryFailureDoesNotAbortOtherEvents() {
    registry.failing.add(11L);
    locator.routes.put(12L, List.of(route(12L, "dev-1", "node-a", "conn-2")));
    client.configured.add("node-a");

    PushDispatcher.DispatchSummary summary =
        dispatcher(100).dispatch(List.of(event("copy-1", 11L), event("copy-2", 12L)));

    assertThat(summary.registryFailures()).isEqualTo(1);
    assertThat(summary.routeFailures()).isZero();
    assertThat(summary.delivered()).isEqualTo(1);
  }

  @Test
  void presenceFailureDoesNotAbortOtherEvents() {
    locator.failing.add(11L);
    locator.routes.put(12L, List.of(route(12L, "dev-1", "node-a", "conn-2")));
    client.configured.add("node-a");

    PushDispatcher.DispatchSummary summary =
        dispatcher(100).dispatch(List.of(event("copy-1", 11L), event("copy-2", 12L)));

    assertThat(summary.routeFailures()).isEqualTo(1);
    assertThat(summary.delivered()).isEqualTo(1);
  }

  @Test
  void dispatchesEveryMemberInShardEvent() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    locator.routes.put(12L, List.of(route(12L, "dev-2", "node-a", "conn-2")));
    client.configured.add("node-a");
    MessageCreatedEvent shard =
        new MessageCreatedEvent(
            "copy-shard",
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
            11L,
            List.of(11L, 12L),
            0,
            1);

    PushDispatcher.DispatchSummary summary = dispatcher(100).dispatch(List.of(shard));

    assertThat(summary.targets()).isEqualTo(2);
    assertThat(summary.delivered()).isEqualTo(2);
    assertThat(summary.duplicates()).isZero();
    assertThat(targets("node-a"))
        .extracting(PushTarget::getTargetMemberId)
        .containsExactlyInAnyOrder(11L, 12L);
  }

  @Test
  void legacyEventWithoutMemberListUsesTargetMemberId() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    client.configured.add("node-a");
    MessageCreatedEvent legacy =
        new MessageCreatedEvent(
            "copy-legacy",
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
            11L,
            List.of(),
            0,
            0);

    PushDispatcher.DispatchSummary summary = dispatcher(100).dispatch(List.of(legacy));

    assertThat(summary.delivered()).isEqualTo(1);
    assertThat(targets("node-a")).extracting(PushTarget::getTargetMemberId).containsExactly(11L);
  }

  @Test
  void unsupportedMessageTypeIsSkipped() {
    MessageCreatedEvent event =
        new MessageCreatedEvent(
            "copy-1",
            1L,
            "uuid-1",
            1L,
            200L,
            "GROUP",
            5L,
            10L,
            "dev-1",
            "cmid-1",
            "UNKNOWN",
            "hello",
            null,
            null,
            0L,
            null,
            null,
            1L,
            2L,
            11L,
            List.of(11L),
            0,
            1);

    PushDispatcher.DispatchSummary summary = dispatcher(100).dispatch(List.of(event));

    assertThat(summary.unsupported()).isEqualTo(1);
    assertThat(client.calls).isEmpty();
  }

  @Test
  void offlineWriteFailureIsCountedButDoesNotAbortDispatch() {
    registry.devices.put(11L, List.of("dev-1"));
    offlineStore.failing = true;

    PushDispatcher.DispatchSummary summary =
        dispatcher(100).dispatch(List.of(event("copy-1", 11L)));

    assertThat(summary.offlineFailures()).isEqualTo(1);
    assertThat(summary.noRoutes()).isEqualTo(1);
    assertThat(metrics.snapshot().offlineWriteFailure()).isEqualTo(1);
    assertThat(metrics.snapshot().offlineWriteSuccess()).isZero();
  }

  @Test
  void mapsAttachmentReferenceIntoPushMessageWithoutText() {
    locator.routes.put(11L, List.of(route(11L, "dev-1", "node-a", "conn-1")));
    client.configured.add("node-a");
    MessageCreatedEvent event =
        new MessageCreatedEvent(
            "copy-1",
            1L,
            "uuid-1",
            1L,
            200L,
            "GROUP",
            5L,
            10L,
            "dev-origin",
            "cmid-1",
            "IMAGE",
            null,
            "file-1",
            "photo.png",
            1024L,
            "image/png",
            "sha256-abc",
            100L,
            200L,
            11L,
            List.of(11L),
            0,
            1);

    dispatcher(100).dispatch(List.of(event));

    PushMessage pushed = targets("node-a").get(0).getMessage();
    assertThat(pushed.getText()).isEmpty();
    assertThat(pushed.hasAttachment()).isTrue();
    assertThat(pushed.getAttachment().getFileId()).isEqualTo("file-1");
    assertThat(pushed.getAttachment().getFileName()).isEqualTo("photo.png");
    assertThat(pushed.getAttachment().getFileSize()).isEqualTo(1024L);
    assertThat(pushed.getAttachment().getContentType()).isEqualTo("image/png");
    assertThat(pushed.getAttachment().getChecksum()).isEqualTo("sha256-abc");
  }

  private PushDispatcher dispatcher(int maxTargetsPerBatch) {
    return dispatcher(maxTargetsPerBatch, true);
  }

  private PushDispatcher dispatcher(int maxTargetsPerBatch, boolean offlineEnabled) {
    DispatchProperties.Push push = new DispatchProperties.Push(maxTargetsPerBatch, 1000L);
    OfflineMessageWriter writer =
        new DefaultOfflineMessageWriter(offlineStore, offlineEnabled, metrics);
    return new PushDispatcher(locator, client, registry, writer, push);
  }

  private List<PushTarget> targets(String nodeId) {
    return client.calls.get(nodeId).stream().flatMap(List::stream).toList();
  }

  private static PresenceRoute route(
      long memberId, String deviceId, String nodeId, String connectionId) {
    return new PresenceRoute(1L, memberId, deviceId, nodeId, connectionId, Long.MAX_VALUE);
  }

  private static MessageCreatedEvent event(String copyId, long targetMemberId) {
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
        targetMemberId,
        List.of(targetMemberId),
        0,
        1);
  }

  private record SavedOffline(
      long tenantId, long memberId, String deviceId, OfflineMessage message) {}

  private static final class FakeLocator implements PresenceRouteLocator {

    private final Map<Long, List<PresenceRoute>> routes = new LinkedHashMap<>();
    private final Set<Long> failing = new HashSet<>();

    @Override
    public List<PresenceRoute> findRoutes(long tenantId, long memberId) {
      if (failing.contains(memberId)) {
        throw new IllegalStateException("redis unavailable");
      }
      return routes.getOrDefault(memberId, List.of());
    }
  }

  private static final class FakeDeviceRegistry implements DeviceRegistryReader {

    private final Map<Long, List<String>> devices = new LinkedHashMap<>();
    private final Set<Long> failing = new HashSet<>();
    private int lookups;

    @Override
    public List<String> findDevices(long tenantId, long memberId) {
      lookups++;
      if (failing.contains(memberId)) {
        throw new IllegalStateException("redis unavailable");
      }
      return devices.getOrDefault(memberId, List.of());
    }
  }

  private static final class RecordingOfflineStore implements OfflineMessageStore {

    private final List<SavedOffline> saved = new ArrayList<>();
    private boolean failing;

    @Override
    public void append(long tenantId, long memberId, String deviceId, OfflineMessage message) {
      if (failing) {
        throw new IllegalStateException("redis unavailable");
      }
      saved.add(new SavedOffline(tenantId, memberId, deviceId, message));
    }

    @Override
    public long delete(
        long tenantId, long memberId, String deviceId, long conversationId, List<Long> seqs) {
      return 0;
    }
  }

  private static final class FakePushClient implements PushClient {

    private final Map<String, List<List<PushTarget>>> calls = new LinkedHashMap<>();
    private final Set<String> configured = new HashSet<>();
    private final Set<String> notConnectedDevices = new HashSet<>();
    private final Set<String> failingNodes = new HashSet<>();

    @Override
    public boolean isConfigured(String nodeId) {
      return configured.contains(nodeId);
    }

    @Override
    public PushBatchResponse pushBatch(String nodeId, List<PushTarget> targets) {
      calls.computeIfAbsent(nodeId, ignored -> new ArrayList<>()).add(List.copyOf(targets));
      if (failingNodes.contains(nodeId)) {
        throw new IllegalStateException("connect unavailable");
      }
      PushBatchResponse.Builder response = PushBatchResponse.newBuilder().setNodeId(nodeId);
      for (PushTarget target : targets) {
        response.addResults(
            PushResult.newBuilder()
                .setDeviceId(target.getDeviceId())
                .setConnectionId(target.getConnectionId())
                .setStatus(
                    notConnectedDevices.contains(target.getDeviceId())
                        ? PushStatus.NOT_CONNECTED
                        : PushStatus.DELIVERED));
      }
      return response.build();
    }

    @Override
    public void close() {}
  }
}
