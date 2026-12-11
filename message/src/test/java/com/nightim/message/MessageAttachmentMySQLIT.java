package com.nightim.message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nightim.common.error.BusinessException;
import com.nightim.message.message.dto.MessageType;
import com.nightim.message.message.dto.SendMessageCommand;
import com.nightim.message.message.dto.SendMessageResult;
import com.nightim.message.message.service.MessageSendService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 需要真实 MySQL（已执行 V6）的附件绑定集成测试。默认构建不会运行： 设置 NIGHT_IM_MYSQL_URL / NIGHT_IM_MYSQL_USERNAME /
 * NIGHT_IM_MYSQL_PASSWORD 后手动执行。 不连接对象存储：只验证元数据 PENDING -> BOUND 的事务绑定与权限，不验证真实上传/下载。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "NIGHT_IM_MYSQL_URL", matches = ".+")
class MessageAttachmentMySQLIT {

  @Autowired private MessageSendService messageSendService;

  @Autowired private JdbcTemplate jdbcTemplate;

  private long tenantId;
  private long conversationId;
  private long senderMemberId;
  private long peerMemberId;
  private final List<String> fileIds = new ArrayList<>();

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
    for (String fileId : fileIds) {
      jdbcTemplate.update(
          "DELETE FROM im_attachment WHERE tenant_id = ? AND file_id = ?", tenantId, fileId);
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
  void bindsPendingAttachmentToMessageAndRejectsReuse() throws Exception {
    String fileId = insertAttachment(senderMemberId);

    SendMessageResult result = messageSendService.send(attachmentCommand(senderMemberId, fileId));

    assertThat(result.seq()).isEqualTo(1L);
    Map<String, Object> message =
        jdbcTemplate.queryForMap(
            """
                SELECT id, msg_type, payload_json
                FROM im_message
                WHERE tenant_id = ? AND conversation_id = ?
                """,
            tenantId,
            conversationId);
    assertThat(message.get("msg_type")).isEqualTo("IMAGE");
    // payload_json 是 MySQL JSON 列，会规范化空格，按结构断言而不是字符串格式。
    com.fasterxml.jackson.databind.JsonNode payload =
        new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree((String) message.get("payload_json"));
    assertThat(payload.get("fileId").asText()).isEqualTo(fileId);
    assertThat(payload.get("fileName").asText()).isEqualTo("photo.png");
    assertThat(payload.has("text")).isFalse();

    Map<String, Object> attachment =
        jdbcTemplate.queryForMap(
            """
                SELECT status, conversation_id, message_id, bound_at
                FROM im_attachment
                WHERE tenant_id = ? AND file_id = ?
                """,
            tenantId,
            fileId);
    assertThat(attachment.get("status")).isEqualTo("BOUND");
    assertThat(((Number) attachment.get("conversation_id")).longValue()).isEqualTo(conversationId);
    assertThat(((Number) attachment.get("message_id")).longValue())
        .isEqualTo(((Number) message.get("id")).longValue());
    assertThat(attachment.get("bound_at")).isNotNull();

    // 同一 file_id 不能被第二条消息复用；校验在写事务之前失败，不产生新消息。
    assertThatThrownBy(() -> messageSendService.send(attachmentCommand(senderMemberId, fileId)))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40905));
    assertThat(messageCount()).isEqualTo(1);
  }

  @Test
  void rejectsAttachmentUploadedByAnotherMember() {
    String fileId = insertAttachment(peerMemberId);

    assertThatThrownBy(() -> messageSendService.send(attachmentCommand(senderMemberId, fileId)))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40305));
    assertThat(messageCount()).isZero();
    assertThat(attachmentStatus(fileId)).isEqualTo("PENDING");
  }

  @Test
  void rejectsUnknownAttachment() {
    assertThatThrownBy(
            () ->
                messageSendService.send(
                    attachmentCommand(senderMemberId, UUID.randomUUID().toString())))
        .isInstanceOf(BusinessException.class)
        .satisfies(ex -> assertThat(((BusinessException) ex).errorCode().code()).isEqualTo(40409));
    assertThat(messageCount()).isZero();
  }

  private long createConversation() {
    String singleKey = "att" + UUID.randomUUID().toString().replace("-", "");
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

  private String insertAttachment(long uploaderMemberId) {
    String fileId = UUID.randomUUID().toString();
    jdbcTemplate.update(
        """
                INSERT INTO im_attachment (tenant_id, file_id, uploader_member_id, storage_key,
                                           file_name, file_size, content_type, checksum, status)
                VALUES (?, ?, ?, ?, 'photo.png', 1024, 'image/png', 'sha256-abc', 'PENDING')
                """,
        tenantId,
        fileId,
        uploaderMemberId,
        "attachments/" + tenantId + "/" + fileId);
    fileIds.add(fileId);
    return fileId;
  }

  private SendMessageCommand attachmentCommand(long memberId, String fileId) {
    return new SendMessageCommand(
        tenantId,
        memberId,
        "it-device",
        conversationId,
        UUID.randomUUID().toString(),
        MessageType.IMAGE,
        null,
        fileId,
        System.currentTimeMillis());
  }

  private int messageCount() {
    Integer count =
        jdbcTemplate.queryForObject(
            """
                SELECT COUNT(*) FROM im_message WHERE tenant_id = ? AND conversation_id = ?
                """,
            Integer.class,
            tenantId,
            conversationId);
    return count == null ? 0 : count;
  }

  private String attachmentStatus(String fileId) {
    return jdbcTemplate.queryForObject(
        """
                SELECT status FROM im_attachment WHERE tenant_id = ? AND file_id = ?
                """,
        String.class,
        tenantId,
        fileId);
  }
}
