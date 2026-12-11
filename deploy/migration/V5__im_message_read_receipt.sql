-- V5：消息已读回执（成员级精确已读）
-- 影响面：仅新增 im_message_read_receipt，不改动 V1~V4；消息主链路与设备同步游标不变。
-- 设计依据：§9.4 精确已读未读、ADR-014/ADR-015。
--   - 唯一键 (tenant_id, message_id, recipient_member_id) 保证同一成员对同一消息只有一条已读事实；
--   - 只记录"已读"事实，不建成员接收表；未读集合需由发送时刻成员快照推导（当前未落库，见 AGENTS）；
--   - last_read_seq 不能替代本表，也不能作为设备同步游标；
--   - 保留期暂不设置，后续按容量评估再定。
-- 执行：mysql -h <host> -u <user> -p night_im < V5__im_message_read_receipt.sql
-- 回滚：rollback/V5__im_message_read_receipt_down.sql

CREATE TABLE im_message_read_receipt (
    id                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id           BIGINT UNSIGNED NOT NULL,
    message_id          BIGINT UNSIGNED NOT NULL COMMENT 'im_message.id（数值主键，不是 message_uuid）',
    recipient_member_id BIGINT UNSIGNED NOT NULL COMMENT 'tenant_member.id，排除发送者',
    read_at             DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_message_recipient (tenant_id, message_id, recipient_member_id),
    KEY idx_tenant_recipient_read_at (tenant_id, recipient_member_id, read_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '成员级已读回执（消息 × 成员）';
