package com.nightim.dispatch.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.event.MessageRecalledEvent;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushResult;
import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.config.PresenceReadMode;
import com.nightim.dispatch.metrics.PresenceReadMetrics;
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

/** RecallPushDispatcher 在 V2 + 批量模式下的分块、失败隔离与指标。 */
class RecallPushDispatcherBatchTest {

  private final BatchLocator locator = new BatchLocator();
  private final FakePushClient client = new FakePushClient();
  private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
  private final RecallPushDispatcher dispatcher =
      new RecallPushDispatcher(
          locator,
          client,
          new DispatchProperties.Push(100, 1000L),
          new DispatchProperties.Presence(200, 10, PresenceReadMode.V2, true, 2, 0, List.of()),
          new PresenceReadMetrics(meterRegistry));

  @Test
  void chunksDistinctMembersAndSkipsFailedMembers() {
    locator.routes.put(10L, List.of(route(10L, "dev-a", "node-a", "conn-a")));
    locator.routes.put(12L, List.of(route(12L, "dev-c", "node-a", "conn-c")));
    locator.failed.add(11L);
    client.configured.add("node-a");

    dispatcher.dispatch(List.of(event("m-1|R|1000", List.of(10L, 10L, 11L, 12L))));

    assertThat(locator.singleCalls).isZero();
    assertThat(locator.batchCalls).containsExactly(List.of(10L, 11L), List.of(12L));
    List<PushTarget> targets = client.calls.get("node-a").stream().flatMap(List::stream).toList();
    assertThat(targets).extracting(PushTarget::getTargetMemberId).containsExactly(10L, 12L);
    assertThat(
            meterRegistry
                .find("nightim.dispatch.presence.chunks")
                .tags("op", "recall", "target", "route", "mode", "batch")
                .counter()
                .count())
        .isEqualTo(2.0);
    assertThat(
            meterRegistry
                .find("nightim.dispatch.presence.push_batch.duration")
                .tags("op", "recall")
                .timer()
                .count())
        .isEqualTo(1L);
  }

  @Test
  void partialMemberStillReceivesConfirmedRoutes() {
    locator.routes.put(10L, List.of(route(10L, "dev-a", "node-a", "conn-a")));
    locator.partial.add(10L);
    client.configured.add("node-a");

    dispatcher.dispatch(List.of(event("m-1|R|1000", List.of(10L))));

    List<PushTarget> targets = client.calls.get("node-a").stream().flatMap(List::stream).toList();
    assertThat(targets).extracting(PushTarget::getDeviceId).containsExactly("dev-a");
  }

  private static PresenceRoute route(
      long memberId, String deviceId, String nodeId, String connectionId) {
    return new PresenceRoute(1L, memberId, deviceId, nodeId, connectionId, Long.MAX_VALUE);
  }

  private static MessageRecalledEvent event(String eventId, List<Long> targetMemberIds) {
    return new MessageRecalledEvent(
        eventId, 1L, 200L, "GROUP", "m-1", 3L, 10L, 10L, 1000L, targetMemberIds);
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
}
