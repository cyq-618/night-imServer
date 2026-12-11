package com.nightim.message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.message.recall.dto.RecallResultView;
import com.nightim.message.recall.dto.RecallSyncView;
import com.nightim.message.recall.service.MessageRecallService;
import com.nightim.message.sync.MessageSyncService;
import com.nightim.message.sync.dto.ConversationSyncView;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 需要真实 MySQL（已执行 V7）的撤回集成测试，同时验证撤回内部 HTTP 与撤回补偿。 默认构建不会运行：设置 NIGHT_IM_MYSQL_URL /
 * NIGHT_IM_MYSQL_USERNAME / NIGHT_IM_MYSQL_PASSWORD 后手动执行。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_MYSQL_URL", matches = ".+")
class MessageRecallMySQLIT {

  @Autowired private MessageRecallService recallService;

  @Autowired private MessageSyncService syncService;

  @Autowired private TestRestTemplate restTemplate;

  @Autowired private JdbcTemplate jdbcTemplate;

  private long tenantId;
  private long conversationId;
  private long senderMemberId;
  private long peerMemberId;

  @BeforeEach
  void setUp() {
    List<Long> tenants =
        jdbcTemplate.queryForList("SELECT id FROM tenant WHERE tenant_code = 'acme'", Long.class);
    Assumptions.assumeFalse(tenants.isEmpty(), "需要 acme 租户种子数据");
    tenantId = tenants.get(0);

    List<Long> memberIds =
        jdbcTemplate.queryForList(
            """
                SELECT m.id
                FROM tenant_member m
                WHERE m.tenant_id = ?
                  AND m.status = 'ACTIVE'
                ORDER BY m.id
                LIMIT 2
                """,
            Long.class,
            tenantId);
    Assumptions.assumeTrue(memberIds.size() >= 2, "需要至少两个 ACTIVE 租户成员");
    senderMemberId = memberIds.get(0);
    peerMemberId = memberIds.get(1);

    conversationId = createConversation();
  }

  @AfterEach
  void tearDown() {
    if (conversationId <= 0) {
      return;
    }
    jdbcTemplate.update(
        "DELETE FROM im_message WHERE tenant_id = ? AND conversation_id = ?",
        tenantId,
        conversationId);
    jdbcTemplate.update(
        "DELETE FROM im_conversation_member WHERE tenant_id = ? AND conversation_id = ?",
        tenantId,
        conversationId);
    jdbcTemplate.update(
        "DELETE FROM im_conversation WHERE tenant_id = ? AND id = ?", tenantId, conversationId);
  }

  @Test
  void recallsOwnMessageIdempotentlyAndServesRecallSync() {
    MessageRow message = insertMessage(1L);

    RecallResultView first = recallService.recall(tenantId, senderMemberId, message.uuid());
    assertThat(first.messageId()).isEqualTo(message.uuid());
    assertThat(first.conversationId()).isEqualTo(conversationId);
    assertThat(first.recalledAt()).isPositive();

    Long recalledBy =
        jdbcTemplate.queryForObject(
            """
                SELECT recalled_by_member_id FROM im_message
                WHERE tenant_id = ? AND id = ?
                """,
            Long.class,
            tenantId,
            message.id());
    assertThat(recalledBy).isEqualTo(senderMemberId);

    RecallResultView duplicate = recallService.recall(tenantId, senderMemberId, message.uuid());
    assertThat(duplicate.recalledAt()).isEqualTo(first.recalledAt());

    ConversationSyncView sync =
        syncService.syncConversation(tenantId, peerMemberId, conversationId, 0L, null);
    assertThat(sync.messages()).hasSize(1);
    assertThat(sync.messages().get(0).recalled()).isTrue();
    assertThat(sync.messages().get(0).text()).isNull();

    RecallSyncView recalls =
        recallService.listRecalls(tenantId, peerMemberId, conversationId, 0L, null);
    assertThat(recalls.items()).hasSize(1);
    assertThat(recalls.items().get(0).messageId()).isEqualTo(message.uuid());
    assertThat(recalls.items().get(0).operatorMemberId()).isEqualTo(senderMemberId);
    assertThat(recalls.scannedThroughRecalledAt()).isEqualTo(first.recalledAt());

    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Actor-Member-Id", String.valueOf(senderMemberId));
    ResponseEntity<ApiResponse<JsonNode>> response =
        restTemplate.exchange(
            "/internal/v1/tenants/" + tenantId + "/messages/" + message.uuid() + "/recall",
            HttpMethod.POST,
            new HttpEntity<>(headers),
            new ParameterizedTypeReference<>() {});
    assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().code()).isZero();
    assertThat(response.getBody().data().get("recalledAt").asLong()).isEqualTo(first.recalledAt());
  }

  @Test
  void rejectsNonSenderAndExpiredRecall() {
    MessageRow message = insertMessage(1L);

    assertThatThrownBy(() -> recallService.recall(tenantId, peerMemberId, message.uuid()))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40307));

    MessageRow expired = insertMessage(2L);
    jdbcTemplate.update(
        """
                UPDATE im_message SET created_at = DATE_SUB(NOW(3), INTERVAL 10 MINUTE)
                WHERE tenant_id = ? AND id = ?
                """,
        tenantId,
        expired.id());

    assertThatThrownBy(() -> recallService.recall(tenantId, senderMemberId, expired.uuid()))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40906));
  }

  private long createConversation() {
    String singleKey = "recall" + UUID.randomUUID().toString().replace("-", "");
    jdbcTemplate.update(
        """
                INSERT INTO im_conversation (tenant_id, conversation_type, group_id, single_key, last_seq, status)
                VALUES (?, 'SINGLE', NULL, ?, 0, 'ACTIVE')
                """,
        tenantId,
        singleKey);
    long id =
        jdbcTemplate.queryForObject(
            """
                SELECT id FROM im_conversation WHERE tenant_id = ? AND single_key = ?
                """,
            Long.class,
            tenantId,
            singleKey);
    jdbcTemplate.update(
        """
                INSERT INTO im_conversation_member (tenant_id, conversation_id, member_id)
                VALUES (?, ?, ?), (?, ?, ?)
                """,
        tenantId,
        id,
        senderMemberId,
        tenantId,
        id,
        peerMemberId);
    return id;
  }

  private MessageRow insertMessage(long seq) {
    String uuid = UUID.randomUUID().toString();
    jdbcTemplate.update(
        """
                INSERT INTO im_message (message_uuid, tenant_id, conversation_id, seq, sender_member_id,
                                        client_msg_id, msg_type, payload_json)
                VALUES (?, ?, ?, ?, ?, ?, 'TEXT', ?)
                """,
        uuid,
        tenantId,
        conversationId,
        seq,
        senderMemberId,
        UUID.randomUUID().toString(),
        "{\"text\":\"recall-it\"}");
    Long id =
        jdbcTemplate.queryForObject(
            """
                SELECT id FROM im_message WHERE tenant_id = ? AND message_uuid = ?
                """,
            Long.class,
            tenantId,
            uuid);
    return new MessageRow(id, uuid);
  }

  private record MessageRow(long id, String uuid) {}
}
