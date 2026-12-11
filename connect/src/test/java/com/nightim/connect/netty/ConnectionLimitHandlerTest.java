package com.nightim.connect.netty;

import static org.assertj.core.api.Assertions.assertThat;

import io.netty.channel.embedded.EmbeddedChannel;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ConnectionLimitHandlerTest {

  @Test
  void rejectsConnectionsBeyondLimitAndReleasesSlotOnClose() {
    AtomicInteger active = new AtomicInteger();
    AtomicInteger rejectedCount = new AtomicInteger();

    EmbeddedChannel first =
        new EmbeddedChannel(new ConnectionLimitHandler(active, 2, rejectedCount::incrementAndGet));
    EmbeddedChannel second =
        new EmbeddedChannel(new ConnectionLimitHandler(active, 2, rejectedCount::incrementAndGet));
    EmbeddedChannel rejected =
        new EmbeddedChannel(new ConnectionLimitHandler(active, 2, rejectedCount::incrementAndGet));

    assertThat(first.isActive()).isTrue();
    assertThat(second.isActive()).isTrue();
    assertThat(rejected.isActive()).isFalse();
    assertThat(active.get()).isEqualTo(2);
    assertThat(rejectedCount.get()).isEqualTo(1);

    first.finishAndReleaseAll();
    assertThat(active.get()).isEqualTo(1);

    EmbeddedChannel next =
        new EmbeddedChannel(new ConnectionLimitHandler(active, 2, rejectedCount::incrementAndGet));
    assertThat(next.isActive()).isTrue();
    second.finishAndReleaseAll();
    next.finishAndReleaseAll();
    rejected.finishAndReleaseAll();
    assertThat(active.get()).isZero();
  }

  @Test
  void doesNotCountOrRejectWhenLimitIsDisabled() {
    AtomicInteger active = new AtomicInteger();
    AtomicInteger rejectedCount = new AtomicInteger();

    EmbeddedChannel first =
        new EmbeddedChannel(new ConnectionLimitHandler(active, 0, rejectedCount::incrementAndGet));
    EmbeddedChannel second =
        new EmbeddedChannel(new ConnectionLimitHandler(active, 0, rejectedCount::incrementAndGet));

    assertThat(first.isActive()).isTrue();
    assertThat(second.isActive()).isTrue();
    assertThat(active.get()).isZero();
    assertThat(rejectedCount.get()).isZero();

    first.finishAndReleaseAll();
    second.finishAndReleaseAll();
  }
}
