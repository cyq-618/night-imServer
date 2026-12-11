-- V2 回滚：仅删除组织架构表，不影响 V1 身份数据。生产回滚需先备份。
DROP TABLE IF EXISTS department_member;
DROP TABLE IF EXISTS department;
