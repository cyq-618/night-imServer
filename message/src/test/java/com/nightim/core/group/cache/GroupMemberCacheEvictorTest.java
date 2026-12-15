package com.nightim.core.group.cache;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nightim.common.cache.GroupMemberCacheKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class GroupMemberCacheEvictorTest {

  private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
  private final GroupMemberCacheEvictor evictor = new GroupMemberCacheEvictor(redisTemplate);

  @AfterEach
  void tearDown() {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.clearSynchronization();
    }
  }

  @Test
  void evictsImmediatelyWithoutTransaction() {
    evictor.evictAfterCommit(1L, 200L);

    verify(redisTemplate).delete(GroupMemberCacheKey.of(1L, 200L));
  }

  @Test
  void waitsForCommitWhenTransactionSynchronizationIsActive() {
    TransactionSynchronizationManager.initSynchronization();

    evictor.evictAfterCommit(1L, 200L);

    verify(redisTemplate, never()).delete(GroupMemberCacheKey.of(1L, 200L));
    for (TransactionSynchronization synchronization :
        TransactionSynchronizationManager.getSynchronizations()) {
      synchronization.afterCommit();
    }
    verify(redisTemplate).delete(GroupMemberCacheKey.of(1L, 200L));
  }

  @Test
  void redisFailureDoesNotBreakGroupChange() {
    when(redisTemplate.delete(GroupMemberCacheKey.of(1L, 200L)))
        .thenThrow(new IllegalStateException("redis down"));

    assertThatCode(() -> evictor.evictAfterCommit(1L, 200L)).doesNotThrowAnyException();
  }
}
