package com.nightim.dispatch.ack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nightim.common.offline.OfflineMessage;
import com.nightim.common.proto.push.v1.ClientAckItem;
import com.nightim.common.proto.push.v1.ClientAckReport;
import com.nightim.common.proto.push.v1.ClientAckResponse;
import com.nightim.dispatch.metrics.DispatchMetrics;
import com.nightim.dispatch.offline.OfflineMessageStore;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ClientAckServiceTest {

  private final RecordingOfflineStore store = new RecordingOfflineStore();
  private final DispatchMetrics metrics = new DispatchMetrics();
  private final ClientAckService service = new ClientAckService(store, metrics);

  @Test
  void groupsSeqsByConversationAndReportsRemovedCount() {
    store.removedPerCall = 1;

    ClientAckResponse response = call(request(item("200", 5L), item("200", 6L), item("201", 7L)));

    assertThat(response.getRemoved()).isEqualTo(2);
    assertThat(store.deletes).hasSize(2);
    assertThat(store.deletes.get(0).conversationId()).isEqualTo(200L);
    assertThat(store.deletes.get(0).seqs()).containsExactly(5L, 6L);
    assertThat(store.deletes.get(1).conversationId()).isEqualTo(201L);
    assertThat(store.deletes.get(1).seqs()).containsExactly(7L);
    assertThat(store.deletes.get(0).deviceId()).isEqualTo("dev-1");
    assertThat(metrics.snapshot().ackRequests()).isEqualTo(1);
    assertThat(metrics.snapshot().ackItems()).isEqualTo(3);
    assertThat(metrics.snapshot().ackRemoved()).isEqualTo(2);
    assertThat(metrics.snapshot().ackFailures()).isZero();
  }

  @Test
  void skipsItemsWithoutValidConversationOrSeq() {
    call(request(item("abc", 5L), item("200", 0L), item("200", 8L)));

    assertThat(store.deletes).hasSize(1);
    assertThat(store.deletes.get(0).conversationId()).isEqualTo(200L);
    assertThat(store.deletes.get(0).seqs()).containsExactly(8L);
  }

  @Test
  void rejectsRequestWithoutValidItems() {
    assertThatThrownBy(() -> call(request(item("abc", 5L))))
        .isInstanceOf(StatusRuntimeException.class)
        .satisfies(
            error ->
                assertThat(((StatusRuntimeException) error).getStatus().getCode())
                    .isEqualTo(Status.Code.INVALID_ARGUMENT));
    assertThat(store.deletes).isEmpty();
  }

  @Test
  void rejectsOversizedBatch() {
    ClientAckItem[] items = new ClientAckItem[201];
    for (int i = 0; i < items.length; i++) {
      items[i] = item("200", i + 1L);
    }

    assertThatThrownBy(() -> call(request(items)))
        .isInstanceOf(StatusRuntimeException.class)
        .satisfies(
            error ->
                assertThat(((StatusRuntimeException) error).getStatus().getCode())
                    .isEqualTo(Status.Code.INVALID_ARGUMENT));
    assertThat(store.deletes).isEmpty();
  }

  @Test
  void rejectsMissingDevice() {
    ClientAckReport request =
        ClientAckReport.newBuilder()
            .setTenantId(1L)
            .setMemberId(11L)
            .addItems(item("200", 5L))
            .build();

    assertThatThrownBy(() -> call(request)).isInstanceOf(StatusRuntimeException.class);
  }

  @Test
  void singleConversationFailureDoesNotAbortOthers() {
    store.failingConversations.add(200L);
    store.removedPerCall = 2;

    ClientAckResponse response = call(request(item("200", 5L), item("201", 6L)));

    assertThat(response.getRemoved()).isEqualTo(2);
    assertThat(store.deletes).hasSize(2);
    assertThat(metrics.snapshot().ackFailures()).isEqualTo(1);
    assertThat(metrics.snapshot().ackRemoved()).isEqualTo(2);
  }

  private ClientAckResponse call(ClientAckReport request) {
    RecordingObserver observer = new RecordingObserver();
    service.reportClientAck(request, observer);
    if (observer.error instanceof RuntimeException runtime) {
      throw runtime;
    }
    if (observer.error != null) {
      throw new IllegalStateException(observer.error);
    }
    return observer.value;
  }

  private static ClientAckReport request(ClientAckItem... items) {
    return ClientAckReport.newBuilder()
        .setTenantId(1L)
        .setMemberId(11L)
        .setDeviceId("dev-1")
        .addAllItems(List.of(items))
        .build();
  }

  private static ClientAckItem item(String conversationId, long seq) {
    return ClientAckItem.newBuilder()
        .setMessageId("m-" + seq)
        .setConversationId(conversationId)
        .setSeq(seq)
        .build();
  }

  private record DeleteCall(
      long tenantId, long memberId, String deviceId, long conversationId, List<Long> seqs) {}

  private static final class RecordingOfflineStore implements OfflineMessageStore {

    private final List<DeleteCall> deletes = new ArrayList<>();
    private final Set<Long> failingConversations = new HashSet<>();
    private long removedPerCall;

    @Override
    public void append(long tenantId, long memberId, String deviceId, OfflineMessage message) {
      throw new UnsupportedOperationException("ACK service must not append offline messages");
    }

    @Override
    public long delete(
        long tenantId, long memberId, String deviceId, long conversationId, List<Long> seqs) {
      deletes.add(new DeleteCall(tenantId, memberId, deviceId, conversationId, List.copyOf(seqs)));
      if (failingConversations.contains(conversationId)) {
        throw new IllegalStateException("redis unavailable");
      }
      return removedPerCall;
    }
  }

  private static final class RecordingObserver implements StreamObserver<ClientAckResponse> {

    private ClientAckResponse value;
    private Throwable error;
    private boolean completed;

    @Override
    public void onNext(ClientAckResponse value) {
      this.value = value;
    }

    @Override
    public void onError(Throwable t) {
      this.error = t;
    }

    @Override
    public void onCompleted() {
      this.completed = true;
    }
  }
}
