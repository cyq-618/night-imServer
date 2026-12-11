-- 回滚 V4：仅删除本阶段新增的权威消息表。
-- 注意：回滚会丢失已持久化的消息正文；生产环境执行前必须先备份。
DROP TABLE IF EXISTS im_message;
