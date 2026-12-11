-- V2：组织架构（部门树 + 成员-部门多对多）
-- 影响面：仅新增表，不改动 V1 身份表；部门与关系表均带 tenant_id，所有查询必须带租户条件。
-- 树形实现：department.parent_id 自关联（0 = 根部门），不引入组织路径列/闭包表。
--   单租户部门量级小，树在应用内存中构建；设计文档 §7.2 中 organization_path 为“二选一”候选，本阶段不采用。
-- 执行：mysql -h <host> -u <user> -p night_im < V2__organization.sql
-- 回滚：rollback/V2__organization_down.sql

CREATE TABLE department (
    id         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id  BIGINT UNSIGNED NOT NULL,
    parent_id  BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '父部门 ID，0 表示根部门',
    name       VARCHAR(128)    NOT NULL COMMENT '部门名称',
    sort_order INT             NOT NULL DEFAULT 0 COMMENT '同级排序，升序',
    status     VARCHAR(32)     NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DISABLED',
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_tenant_parent_name (tenant_id, parent_id, name),
    KEY idx_tenant_parent (tenant_id, parent_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '部门';

CREATE TABLE department_member (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    tenant_id     BIGINT UNSIGNED NOT NULL,
    department_id BIGINT UNSIGNED NOT NULL,
    member_id     BIGINT UNSIGNED NOT NULL COMMENT 'tenant_member.id',
    created_at    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_dept_member (tenant_id, department_id, member_id),
    KEY idx_tenant_member (tenant_id, member_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '成员-部门关系（多对多）';
