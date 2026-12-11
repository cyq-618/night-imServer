-- V7：消息撤回状态
-- 影响面：仅给 im_message 增加可空列与查询索引，不改动 V1~V6、不改唯一键、不动 seq。
-- 设计依据：撤回不物理删除，保留 message_id / seq；撤回事件与同步补偿分别走 MQ/WS 与 HTTP。
--   - recalled_at 为 NULL 表示未撤回；非空值为首次撤回时间，重复撤回不覆盖；
--   - recalled_by_member_id 记录实际执行撤回的成员（当前仅允许发送者本人）；
--   - 索引用于按会话增量拉取 recalled_at > afterRecalledAt 的撤回记录。
-- 执行：mysql -h <host> -u <user> -p night_im < V7__im_message_recall.sql
-- 回滚：rollback/V7__im_message_recall_down.sql

ALTER TABLE im_message
    ADD COLUMN recalled_at DATETIME(3) NULL COMMENT '撤回时间；NULL 表示未撤回' AFTER payload_json,
    ADD COLUMN recalled_by_member_id BIGINT UNSIGNED NULL COMMENT '执行撤回的成员；当前仅发送者本人' AFTER recalled_at,
    ADD KEY idx_tenant_conversation_recalled (tenant_id, conversation_id, recalled_at);
