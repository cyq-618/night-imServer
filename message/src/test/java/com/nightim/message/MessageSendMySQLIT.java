package com.nightim.message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;

import com.nightim.common.error.BusinessException;
import com.nightim.message.message.dto.MessagePayload;
import com.nightim.message.message.dto.MessageType;
import com.nightim.message.message.dto.SendAckStatus;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.dto.SendMessageResult;
import com.nightim.message.message.entity.ImMessage;
import com.nightim.message.message.mq.MessageEventPublisher;
import com.nightim.message.message.service.MessageRecipientExpansionService;
import com.nightim.message.message.service.MessageSendService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 需要真实 MySQL（已执行 V1~V4）的集成测试。默认构建不会运行： 设置 NIGHT_IM_MYSQL_URL / NIGHT_IM_MYSQL_USERNAME /
 * NIGHT_IM_MYSQL_PASSWORD 后手动执行。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = "nightim.message.mq.enabled=true")
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_MYSQL_URL", matches = ".+")
class MessageSendMySQLIT {

  @Autowired private MessageSendService messageSendService;

  @Autowired private MessageRecipientExpansionService recipientExpansionService;

  @Autowired private JdbcTemplate jdbcTemplate;

  @MockBean private MessageEventPublisher publisher;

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

    String singleKey = "it" + UUID.randomUUID().toString().replace("-", "");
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
  void persistsMessageAndAdvancesConversationSeq() {
    String clientMsgId = UUID.randomUUID().toString();

    SendMessageResult result =
        messageSendService.send(command(clientMsgId, senderMemberId, "hello-v4"));

    assertThat(result.status()).isEqualTo(SendAckStatus.OK);
    assertThat(result.messageId()).isNotBlank();
    assertThat(result.seq()).isEqualTo(1L);
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM im_message WHERE client_msg_id = ?
                """,
                Integer.class,
                clientMsgId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT seq FROM im_message WHERE client_msg_id = ?
                """,
                Long.class,
                clientMsgId))
        .isEqualTo(1L);
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT payload_json FROM im_message WHERE client_msg_id = ?
                """,
                String.class,
                clientMsgId))
        .contains("hello-v4");
    assertThat(lastSeq()).isEqualTo(1L);
  }

  @Test
  void duplicateClientMsgIdReturnsDuplicateWithoutNewSeq() {
    String clientMsgId = UUID.randomUUID().toString();
    SendMessageResult first =
        messageSendService.send(command(clientMsgId, senderMemberId, "first"));
    assertThat(first.status()).isEqualTo(SendAckStatus.OK);

    SendMessageResult second =
        messageSendService.send(command(clientMsgId, senderMemberId, "first"));

    assertThat(second.status()).isEqualTo(SendAckStatus.DUPLICATE);
    assertThat(second.messageId()).isNull();
    assertThat(second.seq()).isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM im_message WHERE client_msg_id = ?
                """,
                Integer.class,
                clientMsgId))
        .isEqualTo(1);
    assertThat(lastSeq()).isEqualTo(1L);
  }

  @Test
  void concurrentSendsAllocateDistinctMonotonicSeq() throws Exception {
    int senders = 8;
    ExecutorService pool = Executors.newFixedThreadPool(senders);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<SendMessageResult>> futures = new ArrayList<>();
    try {
      for (int i = 0; i < senders; i++) {
        String clientMsgId = UUID.randomUUID().toString();
        futures.add(
            pool.submit(
                () -> {
                  start.await();
                  return messageSendService.send(
                      command(clientMsgId, senderMemberId, "concurrent"));
                }));
      }
      start.countDown();
      List<Long> seqs = new ArrayList<>();
      for (Future<SendMessageResult> future : futures) {
        SendMessageResult result = future.get(20, TimeUnit.SECONDS);
        assertThat(result.status()).isEqualTo(SendAckStatus.OK);
        seqs.add(result.seq());
      }
      assertThat(seqs).doesNotHaveDuplicates().hasSize(senders);
      assertThat(lastSeq()).isEqualTo((long) senders);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void expandsSingleConversationRecipientFromConversationMembers() {
    ImMessage message = new ImMessage();
    message.setId(1L);
    message.setMessageUuid("it-" + UUID.randomUUID());
    message.setTenantId(tenantId);
    message.setConversationId(conversationId);
    message.setSeq(1L);
    message.setSenderMemberId(senderMemberId);
    message.setClientMsgId("it-expand-" + UUID.randomUUID());
    message.setMsgType("TEXT");

    recipientExpansionService.publishCopies(
        message,
        "SINGLE",
        new MessagePayload("hello", null, null, null, null, null),
        new SendMessageCommand(
            tenantId,
            senderMemberId,
            "it-device",
            conversationId,
            message.getClientMsgId(),
            MessageType.TEXT,
            "hello",
            null,
            0L));

    verify(publisher)
        .publish(
            argThat(
                (com.nightim.common.event.MessageCreatedEvent event) ->
                    event.targetMemberId() == peerMemberId
                        && event.targetMemberIds().equals(java.util.List.of(peerMemberId))
                        && event.copyId().equals(message.getMessageUuid() + "|S|0")
                        && "SINGLE".equals(event.conversationType())
                        && event.senderMemberId() == senderMemberId));
  }

  @Test
  void rejectsSenderOutsideConversation() {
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
            () ->
                messageSendService.send(
                    command(UUID.randomUUID().toString(), outsiders.get(0), "outsider")))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40302));
    assertThat(lastSeq()).isZero();
  }

  private SendMessageCommand command(String clientMsgId, long memberId, String text) {
    return new SendMessageCommand(
        tenantId,
        memberId,
        "it-device",
        conversationId,
        clientMsgId,
        MessageType.TEXT,
        text,
        null,
        System.currentTimeMillis());
  }

  private long lastSeq() {
    Long lastSeq =
        jdbcTemplate.queryForObject(
            "SELECT last_seq FROM im_conversation WHERE tenant_id = ? AND id = ?",
            Long.class,
            tenantId,
            conversationId);
    return lastSeq == null ? 0L : lastSeq;
  }
}
