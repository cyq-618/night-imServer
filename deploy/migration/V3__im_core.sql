-- V3：核心业务（群组、群成员、会话、会话成员）
-- 影响面：仅新增 4 张表，不改动 V1/V2；所有业务查询必须带 tenant_id。
-- 本阶段不写消息、不分配 seq：im_conversation.last_seq 只是会话水位占位，默认 0，由阶段 4 的消息事务维护。
-- 群成员用 status=ACTIVE/LEFT 保留加入/退出关系；会话成员跟随当前群成员，退出时删除会话成员行（历史消息仍保留）。
-- 单聊唯一性：single_key = "较小memberId:较大memberId"，UNIQUE(tenant_id, single_key) 防并发重复建会话；
--   群会话 single_key 为 NULL，MySQL 唯一索引允许多个 NULL。
-- 不引入 join_seq/leave_seq、群成员版本号或会话变更事件表（设计文档标注未定案）。
-- 执行：mysql -h <host> -u <user> -p night_im < V3__im_core.sql
-- 回滚：rollback/V3__im_core_down.sql

CREATE TABLE im_group (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id       BIGINT UNSIGNED NOT NULL,
    name            VARCHAR(128)    NOT NULL COMMENT '群名称',
    owner_member_id BIGINT UNSIGNED NOT NULL COMMENT '群主 tenant_member.id',
    status          VARCHAR(32)     NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DISMISSED',
    created_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_tenant_status (tenant_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '群组';

CREATE TABLE im_group_member (
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id  BIGINT UNSIGNED NOT NULL,
    group_id   BIGINT UNSIGNED NOT NULL,
    member_id  BIGINT UNSIGNED NOT NULL COMMENT 'tenant_member.id',
    role_code  VARCHAR(32)     NOT NULL DEFAULT 'MEMBER' COMMENT 'OWNER/ADMIN/MEMBER',
    status     VARCHAR(32)     NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/LEFT',
    joined_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    left_at    DATETIME(3)     NULL,
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_group_member (tenant_id, group_id, member_id),
    KEY idx_tenant_member_status (tenant_id, member_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '群成员（ACTIVE/LEFT，保留加入退出关系）';

CREATE TABLE im_conversation (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id         BIGINT UNSIGNED NOT NULL,
    conversation_type VARCHAR(32)     NOT NULL COMMENT 'SINGLE/GROUP',
    group_id          BIGINT UNSIGNED NULL COMMENT '群聊关联 im_group.id；单聊为 NULL',
    single_key        VARCHAR(64)     NULL COMMENT '单聊成员对规范键 minMemberId:maxMemberId；群聊为 NULL',
    last_seq          BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '会话最新 seq 水位，阶段 4 维护',
    status            VARCHAR(32)     NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DISMISSED',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_single (tenant_id, single_key),
    UNIQUE KEY uk_tenant_group (tenant_id, group_id),
    KEY idx_tenant_status (tenant_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '会话（单聊/群聊统一模型）';

CREATE TABLE im_conversation_member (
    id              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id       BIGINT UNSIGNED NOT NULL,
    conversation_id BIGINT UNSIGNED NOT NULL,
    member_id       BIGINT UNSIGNED NOT NULL COMMENT 'tenant_member.id',
    joined_at       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    created_at      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_conversation_member (tenant_id, conversation_id, member_id),
    KEY idx_tenant_member (tenant_id, member_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '会话成员（当前可见成员）';
