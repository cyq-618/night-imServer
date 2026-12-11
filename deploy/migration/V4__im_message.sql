-- V4：消息主链路（权威消息正文表）
-- 影响面：仅新增 im_message，不改动 V1/V2/V3；会话 last_seq 由消息事务同事务更新。
-- 设计依据：§6.3、§6.4、§7.3、§7.4、§8.3、§9.2。
--   UNIQUE(client_msg_id) 全系统全局唯一，是发送幂等的最终仲裁；
--   UNIQUE(tenant_id, conversation_id, seq) 保证会话内 seq 唯一，seq 单调递增且允许跳号；
--   payload_json 只存一份权威正文（文本或附件引用快照），群消息副本不入库。
-- message_uuid 是服务端生成的消息标识，用于副本/事件标识 copy.uuid = message_uuid + "|G|" + memberId。
-- 执行：mysql -h <host> -u <user> -p night_im < V4__im_message.sql
-- 回滚：rollback/V4__im_message_down.sql

CREATE TABLE im_message (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    message_uuid     CHAR(36)        NOT NULL COMMENT '服务端消息 UUID，用于副本/事件标识',
    tenant_id        BIGINT UNSIGNED NOT NULL,
    conversation_id  BIGINT UNSIGNED NOT NULL,
    seq              BIGINT UNSIGNED NOT NULL COMMENT '会话内单调递增，允许跳号',
    sender_member_id BIGINT UNSIGNED NOT NULL COMMENT 'tenant_member.id',
    client_msg_id    VARCHAR(64)     NOT NULL COMMENT '客户端幂等键，全系统全局唯一',
    msg_type         VARCHAR(32)     NOT NULL COMMENT 'TEXT/IMAGE/FILE/VOICE',
    payload_json     JSON            NOT NULL COMMENT '权威正文或附件引用快照，只存一份',
    created_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_client_msg_id (client_msg_id),
    UNIQUE KEY uk_message_uuid (message_uuid),
    UNIQUE KEY uk_tenant_conversation_seq (tenant_id, conversation_id, seq)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '权威消息正文（群消息副本不入库）';
