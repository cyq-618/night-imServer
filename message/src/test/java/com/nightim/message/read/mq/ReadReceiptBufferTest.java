package com.nightim.message.read.mq;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ReadReceiptBufferTest {

  private ReadReceiptBuffer buffer(int maxEvents) {
    return new ReadReceiptBuffer(
        new ReadReceiptMqProperties(
            true, "127.0.0.1:9876", "im-read-receipt", "group", 4, 8, 60_000L, 500, maxEvents));
  }

  @Test
  void dedupesReadersWithinSenderGroup() {
    ReadReceiptBuffer buffer = buffer(10);

    assertThat(buffer.add(1L, 12L, 101L, 10L)).isTrue();
    assertThat(buffer.add(1L, 12L, 101L, 10L)).isTrue();
    assertThat(buffer.add(1L, 12L, 101L, 11L)).isTrue();
    assertThat(buffer.size()).isEqualTo(2);

    List<ReadReceiptBuffer.Snapshot> snapshots = buffer.drainAll();
    assertThat(snapshots).hasSize(1);
    assertThat(snapshots.get(0).messages().get(101L)).containsExactly(10L, 11L);
    assertThat(buffer.size()).isZero();
  }

  @Test
  void rejectsWhenBufferFull() {
    ReadReceiptBuffer buffer = buffer(1);

    assertThat(buffer.add(1L, 12L, 101L, 10L)).isTrue();
    assertThat(buffer.add(1L, 12L, 101L, 11L)).isFalse();
  }

  @Test
  void drainExpiredHonorsCutoff() {
    ReadReceiptBuffer buffer = buffer(10);
    buffer.add(1L, 12L, 101L, 10L);

    assertThat(buffer.drainExpired(System.currentTimeMillis() - 1)).isEmpty();
    assertThat(buffer.drainExpired(System.currentTimeMillis() + 1)).hasSize(1);
  }

  @Test
  void restorePutsSnapshotBack() {
    ReadReceiptBuffer buffer = buffer(10);
    buffer.add(1L, 12L, 101L, 10L);
    List<ReadReceiptBuffer.Snapshot> snapshots = buffer.drainAll();

    buffer.restore(snapshots);

    assertThat(buffer.size()).isEqualTo(1);
    assertThat(buffer.drainAll().get(0).messages().get(101L)).containsExactly(10L);
  }
}
