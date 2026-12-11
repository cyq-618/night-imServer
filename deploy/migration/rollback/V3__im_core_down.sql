-- V3 回滚：仅删除核心业务表，不影响 V1 身份与 V2 组织数据。生产回滚需先备份。
DROP TABLE IF EXISTS im_conversation_member;
DROP TABLE IF EXISTS im_conversation;
DROP TABLE IF EXISTS im_group_member;
DROP TABLE IF EXISTS im_group;
