-- V7 回滚：移除撤回字段与索引。
-- 注意：回滚会丢失已撤回状态，消息正文从未被删除，回滚后消息会重新展示原文。
ALTER TABLE im_message
    DROP INDEX idx_tenant_conversation_recalled,
    DROP COLUMN recalled_by_member_id,
    DROP COLUMN recalled_at;
