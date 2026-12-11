package com.nightim.dispatch.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.event.MessageRecalledEvent;
import com.nightim.common.presence.PresenceRoute;
import com.nightim.common.proto.push.v1.PushBatchResponse;
import com.nightim.common.proto.push.v1.PushMessage;
import com.nightim.common.proto.push.v1.PushResult;
import com.nightim.common.proto.push.v1.PushStatus;
import com.nightim.common.proto.push.v1.PushTarget;
import com.nightim.dispatch.presence.PresenceRouteLocator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RecallPushDispatcherTest {

  private final FakeLocator locator = new FakeLocator();
  private final FakePushClient client = new FakePushClient();
  private final RecallPushDispatcher dispatcher =
      new RecallPushDispatcher(locator, client, 100, new CopyDeduplicator(100));

  @Test
  void pushesRecallToOnlineDevicesOfEveryTargetMember() {
    locator.routes.put(10L, List.of(route(10L, "dev-1", "node-a", "conn-1")));
    locator.routes.put(11L, List.of(route(11L, "dev-2", "node-a", "conn-2")));
    client.configured.add("node-a");

    dispatcher.dispatch(List.of(event("m-1|R|1000", List.of(10L, 11L))));

    List<PushTarget> targets = targets("node-a");
    assertThat(targets).extracting(PushTarget::getTargetMemberId).containsExactly(10L, 11L);
    PushMessage message = targets.get(0).getMessage();
    assertThat(message.getRecalled()).isTrue();
    assertThat(message.getMessageId()).isEqualTo("m-1");
    assertThat(message.getConversationId()).isEqualTo("200");
    assertThat(message.getSeq()).isEqualTo(3L);
    assertThat(message.getOperatorMemberId()).isEqualTo(10L);
    assertThat(message.getRecalledAt()).isEqualTo(1000L);
    assertThat(message.getText()).isEmpty();
  }

  @Test
  void duplicateEventIsPushedOnlyOnce() {
    locator.routes.put(10L, List.of(route(10L, "dev-1", "node-a", "conn-1")));
    client.configured.add("node-a");
    MessageRecalledEvent event = event("m-1|R|1000", List.of(10L));

    dispatcher.dispatch(List.of(event));
    dispatcher.dispatch(List.of(event));

    assertThat(client.calls.get("node-a")).hasSize(1);
  }

  @Test
  void offlineMembersAreSkippedWithoutOfflineWrite() {
    locator.routes.put(10L, List.of());

    dispatcher.dispatch(List.of(event("m-1|R|1000", List.of(10L))));

    assertThat(client.calls).isEmpty();
  }

  @Test
  void unknownNodeDoesNotThrow() {
    locator.routes.put(10L, List.of(route(10L, "dev-1", "node-x", "conn-1")));

    dispatcher.dispatch(List.of(event("m-1|R|1000", List.of(10L))));

    assertThat(client.calls).isEmpty();
  }

  private List<PushTarget> targets(String nodeId) {
    return client.calls.get(nodeId).stream().flatMap(List::stream).toList();
  }

  private static PresenceRoute route(
      long memberId, String deviceId, String nodeId, String connectionId) {
    return new PresenceRoute(1L, memberId, deviceId, nodeId, connectionId, Long.MAX_VALUE);
  }

  private static MessageRecalledEvent event(String eventId, List<Long> targetMemberIds) {
    return new MessageRecalledEvent(
        eventId, 1L, 200L, "GROUP", "m-1", 3L, 10L, 10L, 1000L, targetMemberIds);
  }

  private static final class FakeLocator implements PresenceRouteLocator {

    private final Map<Long, List<PresenceRoute>> routes = new LinkedHashMap<>();

    @Override
    public List<PresenceRoute> findRoutes(long tenantId, long memberId) {
      return routes.getOrDefault(memberId, List.of());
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
