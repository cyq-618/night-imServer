-- V1：身份域基础表（租户、全局账号、凭证、租户成员、角色、设备、刷新会话）
-- 影响面：仅新增表，不改动既有表；身份表数据量小，按共享库 + tenant_id 逻辑隔离。
-- 执行：mysql -h <host> -u <user> -p night_im < V1__identity.sql
-- 回滚：rollback/V1__identity_down.sql

CREATE TABLE tenant (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_code VARCHAR(64)     NOT NULL COMMENT '租户编码，全局唯一',
    name        VARCHAR(128)    NOT NULL COMMENT '租户名称',
    status      VARCHAR(32)     NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DISABLED',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_code (tenant_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '租户';

CREATE TABLE user_account (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    username     VARCHAR(64)     NOT NULL COMMENT '全局登录名，全局唯一',
    display_name VARCHAR(128)    NOT NULL COMMENT '默认展示名',
    avatar_url   VARCHAR(512)    NULL,
    status       VARCHAR(32)     NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DISABLED',
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_username (username)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '全局登录账号';

CREATE TABLE user_credential (
    user_id       BIGINT UNSIGNED NOT NULL,
    password_hash VARCHAR(255)    NOT NULL COMMENT 'BCrypt/Argon2id 哈希，禁止明文',
    algorithm     VARCHAR(32)     NOT NULL DEFAULT 'BCRYPT' COMMENT 'BCRYPT/ARGON2ID',
    updated_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '账号密码凭证';

CREATE TABLE tenant_member (
    id           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id    BIGINT UNSIGNED NOT NULL,
    user_id      BIGINT UNSIGNED NOT NULL,
    member_no    VARCHAR(64)     NULL COMMENT '企业内工号',
    display_name VARCHAR(128)    NOT NULL COMMENT '租户内展示名',
    avatar_url   VARCHAR(512)    NULL,
    status       VARCHAR(32)     NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DISABLED/LEFT',
    joined_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    created_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_user (tenant_id, user_id),
    KEY idx_user (user_id),
    KEY idx_tenant_status (tenant_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '租户成员';

CREATE TABLE tenant_member_role (
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id  BIGINT UNSIGNED NOT NULL,
    member_id  BIGINT UNSIGNED NOT NULL,
    role_code  VARCHAR(64)     NOT NULL COMMENT 'OWNER/ADMIN/MEMBER 或租户自定义角色',
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_member_role (tenant_id, member_id, role_code),
    KEY idx_tenant_role (tenant_id, role_code)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '租户成员角色';

CREATE TABLE user_device (
    id             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id        BIGINT UNSIGNED NOT NULL,
    device_id      VARCHAR(64)     NOT NULL COMMENT '客户端生成并持久化的设备标识',
    platform       VARCHAR(32)     NOT NULL COMMENT 'IOS/ANDROID/WEB/DESKTOP',
    device_name    VARCHAR(128)    NULL,
    last_active_at DATETIME(3)     NULL,
    created_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_device (user_id, device_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '用户设备';

CREATE TABLE user_session (
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id           BIGINT UNSIGNED NOT NULL,
    tenant_id         BIGINT UNSIGNED NOT NULL,
    tenant_member_id  BIGINT UNSIGNED NOT NULL,
    device_id         VARCHAR(64)     NOT NULL,
    refresh_token_hash CHAR(64)       NOT NULL COMMENT 'SHA-256 hex，只存哈希',
    family_id         CHAR(36)        NOT NULL COMMENT '轮换家族，用于重放时整族撤销',
    expires_at        DATETIME(3)     NOT NULL,
    revoked_at        DATETIME(3)     NULL,
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_refresh_token_hash (refresh_token_hash),
    KEY idx_user_tenant (user_id, tenant_id),
    KEY idx_family (family_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '刷新令牌会话（轮换与撤销）';
