package com.nightim.message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.message.message.dto.MessageType;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.service.MessageSendService;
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
 * 需要真实 MySQL（已执行 V1~V4）的增量同步集成测试，同时验证内部 HTTP 接口。默认构建不会运行： 设置 NIGHT_IM_MYSQL_URL /
 * NIGHT_IM_MYSQL_USERNAME / NIGHT_IM_MYSQL_PASSWORD 后手动执行。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_MYSQL_URL", matches = ".+")
class MessageSyncMySQLIT {

  @Autowired private MessageSyncService syncService;

  @Autowired private MessageSendService messageSendService;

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

    String singleKey = "sync" + UUID.randomUUID().toString().replace("-", "");
    jdbcTemplate.update(
        """
                INSERT INTO im_conversation (tenant_id, conversation_type, group_id, single_key, last_seq, status)
                VALUES (?, 'SINGLE', NULL, ?, 0, 'ACTIVE')
                """,
        tenantId,
        singleKey);
    conversationId =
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
        conversationId,
        senderMemberId,
        tenantId,
        conversationId,
        peerMemberId);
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
  void listsWatermarkAndSyncsOwnMessagesWithScannedThroughSeq() {
    send(senderMemberId, "sync-1");
    send(peerMemberId, "sync-2");
    send(senderMemberId, "sync-3");

    assertThat(syncService.listWatermarks(tenantId, senderMemberId))
        .anySatisfy(
            watermark -> {
              assertThat(watermark.conversationId()).isEqualTo(conversationId);
              assertThat(watermark.lastSeq()).isEqualTo(3L);
            });

    ConversationSyncView first =
        syncService.syncConversation(tenantId, senderMemberId, conversationId, 0L, 2);
    assertThat(first.conversationLastSeq()).isEqualTo(3L);
    assertThat(first.scannedThroughSeq()).isEqualTo(2L);
    assertThat(first.hasMore()).isTrue();
    assertThat(first.messages()).extracting(message -> message.seq()).containsExactly(1L, 2L);
    assertThat(first.messages())
        .extracting(message -> message.senderMemberId())
        .containsExactly(senderMemberId, peerMemberId);

    ConversationSyncView second =
        syncService.syncConversation(
            tenantId, senderMemberId, conversationId, first.scannedThroughSeq(), 2);
    assertThat(second.hasMore()).isFalse();
    assertThat(second.scannedThroughSeq()).isEqualTo(3L);
    assertThat(second.messages()).extracting(message -> message.seq()).containsExactly(3L);
    assertThat(second.messages().get(0).senderMemberId()).isEqualTo(senderMemberId);

    ConversationSyncView tail =
        syncService.syncConversation(tenantId, senderMemberId, conversationId, 3L, 2);
    assertThat(tail.messages()).isEmpty();
    assertThat(tail.scannedThroughSeq()).isEqualTo(3L);
    assertThat(tail.hasMore()).isFalse();
  }

  @Test
  void toleratesSeqGapWithoutTreatingItAsLoss() {
    send(senderMemberId, "gap-1");
    insertMessageWithSeq(5L, "gap-5");
    jdbcTemplate.update(
        "UPDATE im_conversation SET last_seq = 5 WHERE tenant_id = ? AND id = ?",
        tenantId,
        conversationId);

    ConversationSyncView first =
        syncService.syncConversation(tenantId, senderMemberId, conversationId, 0L, 1);
    assertThat(first.messages()).extracting(message -> message.seq()).containsExactly(1L);
    assertThat(first.hasMore()).isTrue();
    assertThat(first.scannedThroughSeq()).isEqualTo(1L);

    ConversationSyncView second =
        syncService.syncConversation(
            tenantId, senderMemberId, conversationId, first.scannedThroughSeq(), 10);
    assertThat(second.messages()).extracting(message -> message.seq()).containsExactly(5L);
    assertThat(second.hasMore()).isFalse();
    assertThat(second.scannedThroughSeq()).isEqualTo(5L);
  }

  @Test
  void rejectsOutsiderFromSync() {
    send(senderMemberId, "outsider-sync");
    List<Long> outsiders =
        jdbcTemplate.queryForList(
            """
                SELECT m.id
                FROM tenant_member m
                WHERE m.tenant_id = ?
                  AND m.status = 'ACTIVE'
                  AND m.id NOT IN (?, ?)
                ORDER BY m.id
                LIMIT 1
                """,
            Long.class,
            tenantId,
            senderMemberId,
            peerMemberId);
    Assumptions.assumeFalse(outsiders.isEmpty(), "需要第三个 ACTIVE 租户成员");

    assertThatThrownBy(
            () -> syncService.syncConversation(tenantId, outsiders.get(0), conversationId, 0L, 10))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40302));
  }

  @Test
  void servesSyncOverInternalHttpForMember() {
    insertMessageWithSeq(1L, "http-1");
    insertMessageWithSeq(2L, "http-2");
    jdbcTemplate.update(
        "UPDATE im_conversation SET last_seq = 2 WHERE tenant_id = ? AND id = ?",
        tenantId,
        conversationId);

    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Actor-Member-Id", String.valueOf(senderMemberId));
    ResponseEntity<ApiResponse<JsonNode>> response =
        restTemplate.exchange(
            "/internal/v1/tenants/"
                + tenantId
                + "/sync/conversations/"
                + conversationId
                + "/messages?afterSeq=0&limit=1",
            HttpMethod.GET,
            new HttpEntity<>(headers),
            new ParameterizedTypeReference<>() {});

    assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().code()).isZero();
    JsonNode data = response.getBody().data();
    assertThat(data.get("conversationLastSeq").asLong()).isEqualTo(2L);
    assertThat(data.get("scannedThroughSeq").asLong()).isEqualTo(1L);
    assertThat(data.get("hasMore").asBoolean()).isTrue();
    assertThat(data.get("messages")).hasSize(1);
    assertThat(data.get("messages").get(0).get("seq").asLong()).isEqualTo(1L);

    HttpHeaders offlineHeaders = new HttpHeaders();
    offlineHeaders.set("X-Actor-Member-Id", String.valueOf(senderMemberId));
    offlineHeaders.set("X-Device-Id", "it-device-http");
    ResponseEntity<ApiResponse<JsonNode>> offline =
        restTemplate.exchange(
            "/internal/v1/tenants/"
                + tenantId
                + "/sync/offline/conversations/"
                + conversationId
                + "?afterSeq=0",
            HttpMethod.GET,
            new HttpEntity<>(offlineHeaders),
            new ParameterizedTypeReference<>() {});

    assertThat(offline.getBody()).isNotNull();
    assertThat(offline.getBody().code()).isZero();
    assertThat(offline.getBody().data().get("messages")).isEmpty();

    HttpHeaders outsiderHeaders = new HttpHeaders();
    outsiderHeaders.set("X-Actor-Member-Id", "999999999");
    ResponseEntity<ApiResponse<JsonNode>> forbidden =
        restTemplate.exchange(
            "/internal/v1/tenants/"
                + tenantId
                + "/sync/conversations/"
                + conversationId
                + "/messages?afterSeq=0",
            HttpMethod.GET,
            new HttpEntity<>(outsiderHeaders),
            new ParameterizedTypeReference<>() {});

    assertThat(forbidden.getStatusCode().value()).isEqualTo(403);
    assertThat(forbidden.getBody()).isNotNull();
    assertThat(forbidden.getBody().code()).isEqualTo(40302);
  }

  private void send(long memberId, String text) {
    messageSendService.send(
        new SendMessageCommand(
            tenantId,
            memberId,
            "it-device",
            conversationId,
            UUID.randomUUID().toString(),
            MessageType.TEXT,
            text,
            null,
            System.currentTimeMillis()));
  }

  /** 直接插入指定 seq，模拟事务回滚造成的合法空号；不参与 last_seq 分配。 */
  private void insertMessageWithSeq(long seq, String text) {
    jdbcTemplate.update(
        """
                INSERT INTO im_message (message_uuid, tenant_id, conversation_id, seq, sender_member_id,
                                        client_msg_id, msg_type, payload_json)
                VALUES (?, ?, ?, ?, ?, ?, 'TEXT', ?)
                """,
        UUID.randomUUID().toString(),
        tenantId,
        conversationId,
        seq,
        senderMemberId,
        UUID.randomUUID().toString(),
        "{\"text\":\"" + text + "\"}");
  }
}
