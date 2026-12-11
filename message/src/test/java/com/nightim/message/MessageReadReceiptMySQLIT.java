package com.nightim.message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.nightim.common.api.ApiResponse;
import com.nightim.common.error.BusinessException;
import com.nightim.message.read.dto.ReadReceiptItem;
import com.nightim.message.read.dto.ReadReceiptReportResult;
import com.nightim.message.read.dto.ReadReceiptView;
import com.nightim.message.read.service.ReadReceiptService;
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
 * 需要真实 MySQL（已执行 V9）的已读回执集成测试，同时验证内部 HTTP 查询。默认构建不会运行： 设置 NIGHT_IM_MYSQL_URL /
 * NIGHT_IM_MYSQL_USERNAME / NIGHT_IM_MYSQL_PASSWORD 后手动执行。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_MYSQL_URL", matches = ".+")
class MessageReadReceiptMySQLIT {

  @Autowired private ReadReceiptService readReceiptService;

  @Autowired private TestRestTemplate restTemplate;

  @Autowired private JdbcTemplate jdbcTemplate;

  private long tenantId;
  private long conversationId;
  private long otherConversationId;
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
    otherConversationId = createConversation();
  }

  @AfterEach
  void tearDown() {
    if (conversationId <= 0) {
      return;
    }
    jdbcTemplate.update(
        """
                DELETE r FROM im_message_read_receipt r
                JOIN im_message m
                  ON m.id = r.message_id
                 AND m.tenant_id = r.tenant_id
                WHERE r.tenant_id = ?
                  AND m.conversation_id IN (?, ?)
                """,
        tenantId,
        conversationId,
        otherConversationId);
    jdbcTemplate.update(
        "DELETE FROM im_message WHERE tenant_id = ? AND conversation_id IN (?, ?)",
        tenantId,
        conversationId,
        otherConversationId);
    jdbcTemplate.update(
        "DELETE FROM im_conversation_member WHERE tenant_id = ? AND conversation_id IN (?, ?)",
        tenantId,
        conversationId,
        otherConversationId);
    jdbcTemplate.update(
        "DELETE FROM im_conversation WHERE tenant_id = ? AND id IN (?, ?)",
        tenantId,
        conversationId,
        otherConversationId);
  }

  @Test
  void recordsIdempotentlyListsAndServesInternalHttp() {
    MessageRow message = insertMessage(conversationId, senderMemberId, 1L);

    ReadReceiptReportResult first = report(peerMemberId, List.of(item(message.uuid(), 1L)));
    assertThat(first.acceptedCount()).isEqualTo(1);
    assertThat(first.recordedCount()).isEqualTo(1);

    // 重复上报命中已有成员，不新增也不产生重复元素。
    ReadReceiptReportResult duplicate = report(peerMemberId, List.of(item(message.uuid(), 1L)));
    assertThat(duplicate.acceptedCount()).isEqualTo(1);
    assertThat(duplicate.recordedCount()).isZero();

    ReadReceiptView view = readReceiptService.list(tenantId, senderMemberId, message.uuid());
    assertThat(view.readCount()).isEqualTo(1);
    assertThat(view.memberIds()).containsExactly(String.valueOf(peerMemberId));

    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Actor-Member-Id", String.valueOf(senderMemberId));
    ResponseEntity<ApiResponse<JsonNode>> response =
        restTemplate.exchange(
            "/internal/v1/tenants/" + tenantId + "/messages/" + message.uuid() + "/read-receipts",
            HttpMethod.GET,
            new HttpEntity<>(headers),
            new ParameterizedTypeReference<>() {});

    assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().code()).isZero();
    JsonNode data = response.getBody().data();
    assertThat(data.get("readCount").asLong()).isEqualTo(1);
    assertThat(data.get("memberIds")).hasSize(1);
    assertThat(data.get("memberIds").get(0).asText()).isEqualTo(String.valueOf(peerMemberId));
  }

  @Test
  void skipsSenderAndMessagesFromOtherConversations() {
    MessageRow own = insertMessage(conversationId, senderMemberId, 1L);
    MessageRow cross = insertMessage(otherConversationId, peerMemberId, 1L);

    ReadReceiptReportResult result =
        report(senderMemberId, List.of(item(own.uuid(), 1L), item(cross.uuid(), 1L)));

    assertThat(result.acceptedCount()).isZero();
    assertThat(result.recordedCount()).isZero();
    Integer receipts =
        jdbcTemplate.queryForObject(
            """
                SELECT COUNT(*) FROM im_message_read_receipt
                WHERE tenant_id = ? AND message_id IN (?, ?)
                """,
            Integer.class,
            tenantId,
            own.id(),
            cross.id());
    assertThat(receipts).isZero();
  }

  @Test
  void rejectsOutsiderAndUnknownMessageOnList() {
    MessageRow message = insertMessage(conversationId, senderMemberId, 1L);

    assertThatThrownBy(() -> readReceiptService.list(tenantId, 999_999_999L, message.uuid()))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40302));

    assertThatThrownBy(() -> readReceiptService.list(tenantId, senderMemberId, "missing-uuid"))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40402));
  }

  private long createConversation() {
    String singleKey = "read" + UUID.randomUUID().toString().replace("-", "");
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

  private MessageRow insertMessage(long conversation, long sender, long seq) {
    String uuid = UUID.randomUUID().toString();
    jdbcTemplate.update(
        """
                INSERT INTO im_message (message_uuid, tenant_id, conversation_id, seq, sender_member_id,
                                        client_msg_id, msg_type, payload_json)
                VALUES (?, ?, ?, ?, ?, ?, 'TEXT', ?)
                """,
        uuid,
        tenantId,
        conversation,
        seq,
        sender,
        UUID.randomUUID().toString(),
        "{\"text\":\"read-receipt-it\"}");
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

  private ReadReceiptReportResult report(long memberId, List<ReadReceiptItem> items) {
    return readReceiptService.report(tenantId, memberId, String.valueOf(conversationId), items);
  }

  private static ReadReceiptItem item(String messageUuid, long seq) {
    return new ReadReceiptItem(messageUuid, seq);
  }

  private record MessageRow(long id, String uuid) {}
}
