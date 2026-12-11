-- V6：附件元数据（对象存储直传 + 消息绑定）
-- 影响面：仅新增 im_attachment，不改动 V1~V5；im_message 仍只存一份权威正文，
--         附件内容放对象存储，消息 payload_json 只保存 fileId 等引用信息。
-- 设计依据：§13 附件（对象存储、预签名 URL、附件权限）。
--   - file_id 由服务端生成 UUID，客户端上传与发消息都复用它；
--   - status=PENDING 表示已签发上传凭证但尚未绑定消息；BOUND 表示已绑定，不可复用；
--   - 一条消息最多绑定一个附件（当前 WS 协议 oneof 内容），此处只用唯一索引保证 file_id 不重复；
--   - 不在 MySQL 存文件内容，也不建消息接收人/投递副本表。
-- 执行：mysql -h <host> -u <user> -p night_im < V6__im_attachment.sql
-- 回滚：rollback/V6__im_attachment_down.sql

CREATE TABLE im_attachment (
    id                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id          BIGINT UNSIGNED NOT NULL,
    file_id            CHAR(36)        NOT NULL COMMENT '服务端生成的附件 UUID，客户端上传与发消息复用',
    uploader_member_id BIGINT UNSIGNED NOT NULL COMMENT 'tenant_member.id',
    storage_key        VARCHAR(255)    NOT NULL COMMENT '对象存储 Key，不含 bucket',
    file_name          VARCHAR(255)    NOT NULL,
    file_size          BIGINT UNSIGNED NOT NULL,
    content_type       VARCHAR(128)    NOT NULL,
    checksum           VARCHAR(128)    NULL COMMENT '可选，由客户端计算并上报',
    status             VARCHAR(16)     NOT NULL COMMENT 'PENDING=已签发上传凭证；BOUND=已绑定消息',
    conversation_id    BIGINT UNSIGNED NULL COMMENT '绑定后的会话 id',
    message_id         BIGINT UNSIGNED NULL COMMENT '绑定后的 im_message.id',
    created_at         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    bound_at           DATETIME(3)     NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_file (tenant_id, file_id),
    KEY idx_tenant_uploader_created (tenant_id, uploader_member_id, created_at),
    KEY idx_tenant_message (tenant_id, message_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '附件元数据（内容在对象存储）';
