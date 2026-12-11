-- V8：成员级会话已读水位（未读红点辅助）
-- 影响面：新增 im_conversation_read_cursor；不改 im_message、im_conversation、im_message_read_receipt。
--   - last_read_seq 只用于"未读数 / 红点"的快速统计，不替代逐消息已读回执，也不作为设备同步游标；
--   - 已读回执上报、发送者发送消息时推进该水位；未读数为 last_seq - last_read_seq 的近似值，允许跳号偏差；
--   - 新成员没有水位记录时按 0 处理，历史消息算未读（后续如需"入群不红点历史"，由 Core 在加人后初始化水位）。
-- 执行：mysql -h <host> -u <user> -p night_im < V8__im_conversation_read_cursor.sql

CREATE TABLE im_conversation_read_cursor (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id       BIGINT UNSIGNED NOT NULL,
    conversation_id BIGINT UNSIGNED NOT NULL,
    member_id       BIGINT UNSIGNED NOT NULL,
    last_read_seq   BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '成员在该会话已读到的最大 seq（水位，非设备同步游标）',
    updated_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_conversation_member (tenant_id, conversation_id, member_id),
    KEY idx_tenant_member (tenant_id, member_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '成员级会话已读水位（未读红点辅助）';
