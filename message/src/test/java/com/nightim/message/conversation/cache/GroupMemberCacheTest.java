package com.nightim.message.conversation.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.nightim.common.cache.GroupMemberCacheKey;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class GroupMemberCacheTest {

  private static final long TENANT_ID = 1L;
  private static final long CONVERSATION_ID = 200L;
  private static final String KEY = GroupMemberCacheKey.of(TENANT_ID, CONVERSATION_ID);

  private final MessageConversationMapper conversationMapper =
      mock(MessageConversationMapper.class);
  private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> valueOperations = mock(ValueOperations.class);

  @Test
  void returnsCachedMembersWithoutQueryingDatabase() {
    when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    when(valueOperations.get(KEY)).thenReturn("11,12,13");
    GroupMemberCache cache = cache(true);

    assertThat(cache.getMemberIds(TENANT_ID, CONVERSATION_ID)).containsExactly(11L, 12L, 13L);
    verifyNoInteractions(conversationMapper);
  }

  @Test
  void rebuildsCacheFromDatabaseOnMiss() {
    when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    when(valueOperations.get(KEY)).thenReturn(null);
    when(conversationMapper.selectMemberIds(TENANT_ID, CONVERSATION_ID))
        .thenReturn(List.of(11L, 12L));
    GroupMemberCache cache = cache(true);

    assertThat(cache.getMemberIds(TENANT_ID, CONVERSATION_ID)).containsExactly(11L, 12L);
    verify(valueOperations).set(KEY, "11,12", Duration.ofMillis(60_000L));
  }

  @Test
  void malformedValueFallsBackToDatabaseAndOverwrites() {
    when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    when(valueOperations.get(KEY)).thenReturn("11,not-a-number");
    when(conversationMapper.selectMemberIds(TENANT_ID, CONVERSATION_ID)).thenReturn(List.of(11L));
    GroupMemberCache cache = cache(true);

    assertThat(cache.getMemberIds(TENANT_ID, CONVERSATION_ID)).containsExactly(11L);
    verify(valueOperations).set(KEY, "11", Duration.ofMillis(60_000L));
  }

  @Test
  void redisReadFailureFallsBackToDatabase() {
    when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    when(valueOperations.get(KEY)).thenThrow(new IllegalStateException("redis down"));
    when(conversationMapper.selectMemberIds(TENANT_ID, CONVERSATION_ID)).thenReturn(List.of(11L));
    GroupMemberCache cache = cache(true);

    assertThat(cache.getMemberIds(TENANT_ID, CONVERSATION_ID)).containsExactly(11L);
  }

  @Test
  void disabledCacheAlwaysQueriesDatabase() {
    when(conversationMapper.selectMemberIds(TENANT_ID, CONVERSATION_ID)).thenReturn(List.of(11L));
    GroupMemberCache cache = cache(false);

    assertThat(cache.getMemberIds(TENANT_ID, CONVERSATION_ID)).containsExactly(11L);
    verify(conversationMapper).selectMemberIds(TENANT_ID, CONVERSATION_ID);
    verify(redisTemplate, never()).opsForValue();
  }

  private GroupMemberCache cache(boolean enabled) {
    return new GroupMemberCache(
        conversationMapper, redisTemplate, new GroupMemberCacheProperties(enabled, 60_000L));
  }
}
