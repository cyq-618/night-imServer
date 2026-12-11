package com.nightim.message.conversation.cache;

import static org.assertj.core.api.Assertions.assertThat;

import com.nightim.common.cache.GroupMemberCacheKey;
import com.nightim.message.conversation.mapper.MessageConversationMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 验证群成员缓存回源 SQL 在真实 MySQL 上的结果。默认不执行： 设置 NIGHT_IM_MYSQL_URL / NIGHT_IM_MYSQL_USERNAME /
 * NIGHT_IM_MYSQL_PASSWORD 后手动执行。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_MYSQL_URL", matches = ".+")
class GroupMemberCacheMySQLIT {

  @Autowired private MessageConversationMapper conversationMapper;

  @Autowired private GroupMemberCache groupMemberCache;

  @Autowired private StringRedisTemplate redisTemplate;

  @Autowired private JdbcTemplate jdbcTemplate;

  private long tenantId;
  private long groupId;
  private long conversationId;
  private long senderMemberId;
  private String groupName;

  @BeforeEach
  void setUp() {
    List<Long> tenants =
        jdbcTemplate.queryForList("SELECT id FROM tenant WHERE tenant_code = 'acme'", Long.class);
    Assumptions.assumeFalse(tenants.isEmpty(), "需要 acme 租户种子数据");
    tenantId = tenants.get(0);

    List<Long> memberIds =
        jdbcTemplate.queryForList(
            """
                SELECT id
                FROM tenant_member
                WHERE tenant_id = ?
                  AND status = 'ACTIVE'
                ORDER BY id
                LIMIT 3
                """,
            Long.class,
            tenantId);
    Assumptions.assumeTrue(memberIds.size() >= 3, "需要至少三个 ACTIVE 租户成员");
    senderMemberId = memberIds.get(0);

    groupName = "cache-it-" + UUID.randomUUID();
    jdbcTemplate.update(
        """
                INSERT INTO im_group (tenant_id, name, owner_member_id, status)
                VALUES (?, ?, ?, 'ACTIVE')
                """,
        tenantId,
        groupName,
        senderMemberId);
    groupId =
        jdbcTemplate.queryForObject(
            """
                SELECT id FROM im_group WHERE tenant_id = ? AND name = ?
                """,
            Long.class,
            tenantId,
            groupName);

    jdbcTemplate.update(
        """
                INSERT INTO im_conversation (tenant_id, conversation_type, group_id, last_seq, status)
                VALUES (?, 'GROUP', ?, 0, 'ACTIVE')
                """,
        tenantId,
        groupId);
    conversationId =
        jdbcTemplate.queryForObject(
            """
                SELECT id FROM im_conversation WHERE tenant_id = ? AND group_id = ?
                """,
            Long.class,
            tenantId,
            groupId);

    for (Long memberId : memberIds) {
      jdbcTemplate.update(
          """
                    INSERT INTO im_conversation_member (tenant_id, conversation_id, member_id)
                    VALUES (?, ?, ?)
                    """,
          tenantId,
          conversationId,
          memberId);
    }
  }

  @AfterEach
  void tearDown() {
    if (conversationId > 0) {
      redisTemplate.delete(GroupMemberCacheKey.of(tenantId, conversationId));
      jdbcTemplate.update(
          "DELETE FROM im_conversation_member WHERE tenant_id = ? AND conversation_id = ?",
          tenantId,
          conversationId);
      jdbcTemplate.update(
          "DELETE FROM im_conversation WHERE tenant_id = ? AND id = ?", tenantId, conversationId);
    }
    if (groupId > 0) {
      jdbcTemplate.update("DELETE FROM im_group WHERE tenant_id = ? AND id = ?", tenantId, groupId);
    }
  }

  @Test
  void selectsAllMembersForCacheAndRecipientsExcludingSender() {
    List<Long> allMembers = conversationMapper.selectMemberIds(tenantId, conversationId);

    assertThat(allMembers).hasSize(3).isSorted().contains(senderMemberId);
    assertThat(
            conversationMapper.selectRecipientMemberIds(tenantId, conversationId, senderMemberId))
        .hasSize(2)
        .doesNotContain(senderMemberId);
  }

  @Test
  void readsThroughRealRedisAndKeepsServingCacheHit() {
    Assumptions.assumeTrue(System.getenv("NIGHT_IM_REDIS_HOST") != null, "需要真实 Redis");
    String key = GroupMemberCacheKey.of(tenantId, conversationId);
    redisTemplate.delete(key);

    assertThat(groupMemberCache.getMemberIds(tenantId, conversationId)).hasSize(3);
    assertThat(redisTemplate.hasKey(key)).isTrue();

    // 改库后仍应命中缓存，证明第二次读取没有回源。
    jdbcTemplate.update(
        """
                DELETE FROM im_conversation_member
                WHERE tenant_id = ? AND conversation_id = ? AND member_id = ?
                """,
        tenantId,
        conversationId,
        senderMemberId);
    assertThat(groupMemberCache.getMemberIds(tenantId, conversationId)).hasSize(3);
  }
}
