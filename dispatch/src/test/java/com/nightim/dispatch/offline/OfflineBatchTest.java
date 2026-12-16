package com.nightim.dispatch.offline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nightim.common.offline.OfflineMessage;
import com.nightim.dispatch.config.DispatchProperties;
import com.nightim.dispatch.metrics.DispatchMetrics;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class OfflineBatchTest {
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
  private final DispatchMetrics metrics = new DispatchMetrics();
  private final OfflineMessage body =
      new OfflineMessage(
          "copy", "uuid", "300", "GROUP", 5, 1L, "cmid", "TEXT", "body", "", "", 0L, "", "", 100L,
          200L);
  private final List<OfflineCopy> copies =
      List.of(new OfflineCopy(1, 5, "a", body), new OfflineCopy(1, 6, "b", body));
  private final RedisOfflineMessageStore store =
      new RedisOfflineMessageStore(
          redis, new ObjectMapper(), new DispatchProperties.Offline(true, 60000, 500, 20), 32);
  private final DefaultOfflineMessageWriter writer =
      new DefaultOfflineMessageWriter(store, true, metrics);

  @Test
  void lostResponseDoesNotTriggerReplay() {
    doThrow(new IllegalStateException("connection lost"))
        .when(redis)
        .execute(any(RedisScript.class), anyList(), any(Object[].class));
    assertUnknownWithoutReplay();
  }

  @Test
  void shortResponseDoesNotAttributeSuccessToWrongDevice() {
    doReturn(List.of(1L))
        .when(redis)
        .execute(any(RedisScript.class), anyList(), any(Object[].class));
    assertUnknownWithoutReplay();
  }

  @Test
  void splitsSameTenantSameBodyIntoBatchesOfAtMost32Keys() {
    doAnswer(
            invocation -> {
              List<?> keys = invocation.getArgument(1);
              return Collections.nCopies(keys.size(), 1L);
            })
        .when(redis)
        .execute(any(RedisScript.class), anyList(), any(Object[].class));
    List<OfflineCopy> many = new ArrayList<>();
    for (int i = 0; i < 35; i++) {
      many.add(new OfflineCopy(1L, 100L + i, "dev-" + i, body));
    }

    assertThat(writer.writeBatch(many)).containsOnly(OfflineCopy.Result.SAVED);

    ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);
    verify(redis, times(2))
        .execute(any(RedisScript.class), keysCaptor.capture(), any(Object[].class));
    assertThat(keysCaptor.getAllValues()).extracting(List::size).containsExactly(32, 3);
    assertThat(metrics.snapshot().offlineWriteSuccess()).isEqualTo(35);
    assertThat(metrics.snapshot().offlineWriteFailure()).isZero();
  }

  @Test
  void doesNotMergeDifferentTenantOrDifferentBodyObjects() {
    doAnswer(
            invocation -> {
              List<?> keys = invocation.getArgument(1);
              return Collections.nCopies(keys.size(), 1L);
            })
        .when(redis)
        .execute(any(RedisScript.class), anyList(), any(Object[].class));
    OfflineMessage otherBody =
        new OfflineMessage(
            "copy", "uuid", "300", "GROUP", 5, 1L, "cmid", "TEXT", "other", "", "", 0L, "", "",
            100L, 200L);
    List<OfflineCopy> mixed =
        List.of(
            new OfflineCopy(1L, 5L, "a", body),
            new OfflineCopy(2L, 6L, "b", body),
            new OfflineCopy(1L, 7L, "c", otherBody));

    assertThat(writer.writeBatch(mixed)).containsOnly(OfflineCopy.Result.SAVED);

    ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);
    verify(redis, times(3))
        .execute(any(RedisScript.class), keysCaptor.capture(), any(Object[].class));
    assertThat(keysCaptor.getAllValues()).extracting(List::size).containsOnly(1);
  }

  @Test
  void zeroBatchSizeFallsBackToSingleKeyWrites() {
    doAnswer(
            invocation -> {
              List<?> keys = invocation.getArgument(1);
              return Collections.nCopies(keys.size(), 1L);
            })
        .when(redis)
        .execute(any(RedisScript.class), anyList(), any(Object[].class));
    RedisOfflineMessageStore singleStore =
        new RedisOfflineMessageStore(
            redis, new ObjectMapper(), new DispatchProperties.Offline(true, 60000, 500, 20), 0);
    DefaultOfflineMessageWriter singleWriter =
        new DefaultOfflineMessageWriter(singleStore, true, new DispatchMetrics());

    assertThat(singleStore.batched()).isFalse();
    assertThat(singleWriter.batched()).isFalse();
    assertThat(singleWriter.writeBatch(copies))
        .containsExactly(OfflineCopy.Result.SAVED, OfflineCopy.Result.SAVED);
    ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);
    verify(redis, times(2))
        .execute(any(RedisScript.class), keysCaptor.capture(), any(Object[].class));
    assertThat(keysCaptor.getAllValues()).extracting(List::size).containsOnly(1);
  }

  private void assertUnknownWithoutReplay() {
    assertThat(writer.writeBatch(copies))
        .containsExactly(OfflineCopy.Result.UNKNOWN, OfflineCopy.Result.UNKNOWN);
    assertThat(metrics.snapshot().offlineWriteSuccess()).isZero();
    assertThat(metrics.snapshot().offlineWriteFailure()).isEqualTo(2);
    verify(redis, times(1)).execute(any(RedisScript.class), anyList(), any(Object[].class));
    verifyNoMoreInteractions(redis);
  }
}
