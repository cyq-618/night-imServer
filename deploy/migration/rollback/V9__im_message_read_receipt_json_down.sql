-- 回滚 V9：丢弃迁移后的 JSON 回执（含迁移期间新增的已读数据），恢复 V5 快照。
DROP TABLE IF EXISTS im_message_read_receipt;
RENAME TABLE im_message_read_receipt_v5_legacy TO im_message_read_receipt;
