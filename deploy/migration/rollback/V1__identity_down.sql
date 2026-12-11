-- V1 回滚：按依赖逆序删除身份域表。仅用于开发/演练，生产回滚需先备份。
DROP TABLE IF EXISTS user_session;
DROP TABLE IF EXISTS user_device;
DROP TABLE IF EXISTS tenant_member_role;
DROP TABLE IF EXISTS tenant_member;
DROP TABLE IF EXISTS user_credential;
DROP TABLE IF EXISTS user_account;
DROP TABLE IF EXISTS tenant;
