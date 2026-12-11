-- V9：已读回执从"每条消息 × 每位已读成员一行"改为"每条消息一行 + read_members JSON 数组"。
-- 影响：im_message_read_receipt 结构变更；Message 已读上报/查询、Gateway 查询响应同步切换。
-- 上线顺序：先执行本脚本，再部署新版 Message / Gateway；旧代码写入 V5 表，不能与新表混用。
-- 回填：生产环境请按 message_id 范围分批执行下方 INSERT ... SELECT，避免长事务与锁表。
-- 语义：不再保留逐用户 read_at；read_members 元素为字符串形式的成员 ID。

RENAME TABLE im_message_read_receipt TO im_message_read_receipt_v5_legacy;

CREATE TABLE im_message_read_receipt (
    tenant_id    BIGINT UNSIGNED NOT NULL,
    message_id   BIGINT UNSIGNED NOT NULL COMMENT 'im_message.id',
    read_members JSON NOT NULL COMMENT '已读成员 ID 数组，元素为字符串',
    updated_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                 ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (tenant_id, message_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4
  COMMENT = '已读回执（每条消息一行，read_members JSON 数组）';

INSERT INTO im_message_read_receipt (tenant_id, message_id, read_members)
SELECT tenant_id,
       message_id,
       JSON_ARRAYAGG(CAST(recipient_member_id AS CHAR))
FROM im_message_read_receipt_v5_legacy
GROUP BY tenant_id, message_id;
