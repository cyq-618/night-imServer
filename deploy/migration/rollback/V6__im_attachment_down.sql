-- V6 回滚：删除附件元数据表。
-- 注意：只删除引用信息，对象存储中的文件内容需由运维单独清理。
DROP TABLE IF EXISTS im_attachment;
