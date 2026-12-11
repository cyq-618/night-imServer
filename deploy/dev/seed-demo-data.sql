-- NightIM 前端联调演示数据（仅限开发环境）
--
-- 用法（任选其一）：
--   mysql -h 192.168.10.101 -u nightim -p night_im < seed-demo-data.sql
--   或使用任意 MySQL 客户端执行本文件。
--
-- 演示账号（密码统一为 Test@123456）：
--   demo_alice  演示·爱丽丝   产品经理 / 租户 OWNER
--   demo_bob    演示·鲍勃     前端工程师 / 租户 ADMIN
--   demo_carol  演示·卡罗尔   后端工程师 / 租户 MEMBER
--   demo_dave   演示·戴夫     测试工程师 / 租户 MEMBER
--
-- 说明：
--   1. 只写入 tenant_code = 'nightim-demo' 的独立演示租户，不修改 acme / beta 等既有数据；
--   2. 可以重复执行：账号、成员、群、会话、消息均按唯一键幂等写入；
--   3. 密码哈希为 BCrypt(cost=10) 的 Test@123456，仅用于开发联调，禁止用于生产。

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 租户
-- ---------------------------------------------------------------------------
INSERT INTO tenant (tenant_code, name, status)
VALUES ('nightim-demo', 'NightIM 演示企业', 'ACTIVE')
ON DUPLICATE KEY UPDATE name = VALUES(name), status = VALUES(status);

SET @tenant_id := (SELECT id FROM tenant WHERE tenant_code = 'nightim-demo');

-- ---------------------------------------------------------------------------
-- 全局账号与凭证
-- ---------------------------------------------------------------------------
INSERT INTO user_account (username, display_name, avatar_url, status)
VALUES
    ('demo_alice', '演示·爱丽丝', NULL, 'ACTIVE'),
    ('demo_bob', '演示·鲍勃', NULL, 'ACTIVE'),
    ('demo_carol', '演示·卡罗尔', NULL, 'ACTIVE'),
    ('demo_dave', '演示·戴夫', NULL, 'ACTIVE')
ON DUPLICATE KEY UPDATE display_name = VALUES(display_name), status = VALUES(status);

SET @alice_user_id := (SELECT id FROM user_account WHERE username = 'demo_alice');
SET @bob_user_id := (SELECT id FROM user_account WHERE username = 'demo_bob');
SET @carol_user_id := (SELECT id FROM user_account WHERE username = 'demo_carol');
SET @dave_user_id := (SELECT id FROM user_account WHERE username = 'demo_dave');

INSERT INTO user_credential (user_id, password_hash, algorithm)
VALUES
    (@alice_user_id, '$2a$10$mIC26UNHzdxXwkyhspKUA.t1BAh.OuD5H4uSFLDb.dJo0IXkR0f4C', 'BCRYPT'),
    (@bob_user_id, '$2a$10$mIC26UNHzdxXwkyhspKUA.t1BAh.OuD5H4uSFLDb.dJo0IXkR0f4C', 'BCRYPT'),
    (@carol_user_id, '$2a$10$mIC26UNHzdxXwkyhspKUA.t1BAh.OuD5H4uSFLDb.dJo0IXkR0f4C', 'BCRYPT'),
    (@dave_user_id, '$2a$10$mIC26UNHzdxXwkyhspKUA.t1BAh.OuD5H4uSFLDb.dJo0IXkR0f4C', 'BCRYPT')
ON DUPLICATE KEY UPDATE password_hash = VALUES(password_hash), algorithm = VALUES(algorithm);

-- ---------------------------------------------------------------------------
-- 租户成员与角色
-- ---------------------------------------------------------------------------
INSERT INTO tenant_member (tenant_id, user_id, member_no, display_name, avatar_url, status)
VALUES
    (@tenant_id, @alice_user_id, 'D001', '演示·爱丽丝', NULL, 'ACTIVE'),
    (@tenant_id, @bob_user_id, 'D002', '演示·鲍勃', NULL, 'ACTIVE'),
    (@tenant_id, @carol_user_id, 'D003', '演示·卡罗尔', NULL, 'ACTIVE'),
    (@tenant_id, @dave_user_id, 'D004', '演示·戴夫', NULL, 'ACTIVE')
ON DUPLICATE KEY UPDATE
    member_no = VALUES(member_no),
    display_name = VALUES(display_name),
    status = VALUES(status);

SET @alice_member_id := (SELECT id FROM tenant_member WHERE tenant_id = @tenant_id AND user_id = @alice_user_id);
SET @bob_member_id := (SELECT id FROM tenant_member WHERE tenant_id = @tenant_id AND user_id = @bob_user_id);
SET @carol_member_id := (SELECT id FROM tenant_member WHERE tenant_id = @tenant_id AND user_id = @carol_user_id);
SET @dave_member_id := (SELECT id FROM tenant_member WHERE tenant_id = @tenant_id AND user_id = @dave_user_id);

INSERT INTO tenant_member_role (tenant_id, member_id, role_code)
VALUES
    (@tenant_id, @alice_member_id, 'OWNER'),
    (@tenant_id, @bob_member_id, 'ADMIN'),
    (@tenant_id, @carol_member_id, 'MEMBER'),
    (@tenant_id, @dave_member_id, 'MEMBER')
ON DUPLICATE KEY UPDATE role_code = VALUES(role_code);

-- ---------------------------------------------------------------------------
-- 组织架构
-- ---------------------------------------------------------------------------
INSERT INTO department (tenant_id, parent_id, name, sort_order, status)
VALUES
    (@tenant_id, 0, '产品与设计部', 1, 'ACTIVE'),
    (@tenant_id, 0, '技术部', 2, 'ACTIVE')
ON DUPLICATE KEY UPDATE sort_order = VALUES(sort_order), status = VALUES(status);

SET @dept_product_root := (SELECT id FROM department WHERE tenant_id = @tenant_id AND parent_id = 0 AND name = '产品与设计部');
SET @dept_tech_root := (SELECT id FROM department WHERE tenant_id = @tenant_id AND parent_id = 0 AND name = '技术部');

INSERT INTO department (tenant_id, parent_id, name, sort_order, status)
VALUES
    (@tenant_id, @dept_product_root, '产品组', 1, 'ACTIVE'),
    (@tenant_id, @dept_tech_root, '前端组', 1, 'ACTIVE'),
    (@tenant_id, @dept_tech_root, '后端组', 2, 'ACTIVE'),
    (@tenant_id, @dept_tech_root, '测试组', 3, 'ACTIVE')
ON DUPLICATE KEY UPDATE sort_order = VALUES(sort_order), status = VALUES(status);

SET @dept_product := (SELECT id FROM department WHERE tenant_id = @tenant_id AND parent_id = @dept_product_root AND name = '产品组');
SET @dept_frontend := (SELECT id FROM department WHERE tenant_id = @tenant_id AND parent_id = @dept_tech_root AND name = '前端组');
SET @dept_backend := (SELECT id FROM department WHERE tenant_id = @tenant_id AND parent_id = @dept_tech_root AND name = '后端组');
SET @dept_qa := (SELECT id FROM department WHERE tenant_id = @tenant_id AND parent_id = @dept_tech_root AND name = '测试组');

INSERT IGNORE INTO department_member (tenant_id, department_id, member_id)
VALUES
    (@tenant_id, @dept_product, @alice_member_id),
    (@tenant_id, @dept_frontend, @bob_member_id),
    (@tenant_id, @dept_backend, @carol_member_id),
    (@tenant_id, @dept_qa, @dave_member_id);

-- ---------------------------------------------------------------------------
-- 群组
-- ---------------------------------------------------------------------------
INSERT INTO im_group (tenant_id, name, owner_member_id, status)
SELECT @tenant_id, 'NightIM 前端项目组', @alice_member_id, 'ACTIVE'
WHERE NOT EXISTS (
    SELECT 1 FROM im_group WHERE tenant_id = @tenant_id AND name = 'NightIM 前端项目组'
);

INSERT INTO im_group (tenant_id, name, owner_member_id, status)
SELECT @tenant_id, '产品需求同步群', @alice_member_id, 'ACTIVE'
WHERE NOT EXISTS (
    SELECT 1 FROM im_group WHERE tenant_id = @tenant_id AND name = '产品需求同步群'
);

SET @group_frontend := (SELECT id FROM im_group WHERE tenant_id = @tenant_id AND name = 'NightIM 前端项目组' ORDER BY id LIMIT 1);
SET @group_product := (SELECT id FROM im_group WHERE tenant_id = @tenant_id AND name = '产品需求同步群' ORDER BY id LIMIT 1);

UPDATE im_group SET owner_member_id = @alice_member_id, status = 'ACTIVE'
WHERE tenant_id = @tenant_id AND id IN (@group_frontend, @group_product);

INSERT INTO im_group_member (tenant_id, group_id, member_id, role_code, status, left_at)
VALUES
    (@tenant_id, @group_frontend, @alice_member_id, 'OWNER', 'ACTIVE', NULL),
    (@tenant_id, @group_frontend, @bob_member_id, 'ADMIN', 'ACTIVE', NULL),
    (@tenant_id, @group_frontend, @carol_member_id, 'MEMBER', 'ACTIVE', NULL),
    (@tenant_id, @group_frontend, @dave_member_id, 'MEMBER', 'ACTIVE', NULL),
    (@tenant_id, @group_product, @alice_member_id, 'OWNER', 'ACTIVE', NULL),
    (@tenant_id, @group_product, @bob_member_id, 'MEMBER', 'ACTIVE', NULL),
    (@tenant_id, @group_product, @carol_member_id, 'MEMBER', 'ACTIVE', NULL),
    (@tenant_id, @group_product, @dave_member_id, 'MEMBER', 'ACTIVE', NULL)
ON DUPLICATE KEY UPDATE
    role_code = VALUES(role_code),
    status = 'ACTIVE',
    left_at = NULL;

-- ---------------------------------------------------------------------------
-- 会话（两个群聊 + 三个单聊）
-- ---------------------------------------------------------------------------
INSERT INTO im_conversation (tenant_id, conversation_type, group_id, single_key, last_seq, status)
VALUES
    (@tenant_id, 'GROUP', @group_frontend, NULL, 0, 'ACTIVE'),
    (@tenant_id, 'GROUP', @group_product, NULL, 0, 'ACTIVE')
ON DUPLICATE KEY UPDATE status = 'ACTIVE';

SET @conv_frontend := (SELECT id FROM im_conversation WHERE tenant_id = @tenant_id AND group_id = @group_frontend LIMIT 1);
SET @conv_product := (SELECT id FROM im_conversation WHERE tenant_id = @tenant_id AND group_id = @group_product LIMIT 1);

SET @single_key_ab := CONCAT(LEAST(@alice_member_id, @bob_member_id), ':', GREATEST(@alice_member_id, @bob_member_id));
SET @single_key_ac := CONCAT(LEAST(@alice_member_id, @carol_member_id), ':', GREATEST(@alice_member_id, @carol_member_id));
SET @single_key_bc := CONCAT(LEAST(@bob_member_id, @carol_member_id), ':', GREATEST(@bob_member_id, @carol_member_id));

INSERT INTO im_conversation (tenant_id, conversation_type, group_id, single_key, last_seq, status)
VALUES
    (@tenant_id, 'SINGLE', NULL, @single_key_ab, 0, 'ACTIVE'),
    (@tenant_id, 'SINGLE', NULL, @single_key_ac, 0, 'ACTIVE'),
    (@tenant_id, 'SINGLE', NULL, @single_key_bc, 0, 'ACTIVE')
ON DUPLICATE KEY UPDATE status = 'ACTIVE';

SET @conv_ab := (SELECT id FROM im_conversation WHERE tenant_id = @tenant_id AND single_key = @single_key_ab LIMIT 1);
SET @conv_ac := (SELECT id FROM im_conversation WHERE tenant_id = @tenant_id AND single_key = @single_key_ac LIMIT 1);
SET @conv_bc := (SELECT id FROM im_conversation WHERE tenant_id = @tenant_id AND single_key = @single_key_bc LIMIT 1);

INSERT IGNORE INTO im_conversation_member (tenant_id, conversation_id, member_id)
VALUES
    (@tenant_id, @conv_frontend, @alice_member_id),
    (@tenant_id, @conv_frontend, @bob_member_id),
    (@tenant_id, @conv_frontend, @carol_member_id),
    (@tenant_id, @conv_frontend, @dave_member_id),
    (@tenant_id, @conv_product, @alice_member_id),
    (@tenant_id, @conv_product, @bob_member_id),
    (@tenant_id, @conv_product, @carol_member_id),
    (@tenant_id, @conv_product, @dave_member_id),
    (@tenant_id, @conv_ab, @alice_member_id),
    (@tenant_id, @conv_ab, @bob_member_id),
    (@tenant_id, @conv_ac, @alice_member_id),
    (@tenant_id, @conv_ac, @carol_member_id),
    (@tenant_id, @conv_bc, @bob_member_id),
    (@tenant_id, @conv_bc, @carol_member_id);

-- ---------------------------------------------------------------------------
-- 消息
-- ---------------------------------------------------------------------------
INSERT INTO im_message
    (message_uuid, tenant_id, conversation_id, seq, sender_member_id, client_msg_id, msg_type, payload_json, created_at)
VALUES
    ('a0000000-0000-4000-8000-000000000001', @tenant_id, @conv_ab, 1, @alice_member_id, 'seed-demo-ab-001', 'TEXT', JSON_OBJECT('text', 'Bob，前端开发手册里的同步策略你看了吗？'), '2026-12-02 09:00:00'),
    ('a0000000-0000-4000-8000-000000000002', @tenant_id, @conv_ab, 2, @bob_member_id, 'seed-demo-ab-002', 'TEXT', JSON_OBJECT('text', '看了，设备游标按 device_id + conversation_id 存 IndexedDB，对吧？'), '2026-12-02 09:01:30'),
    ('a0000000-0000-4000-8000-000000000003', @tenant_id, @conv_ab, 3, @alice_member_id, 'seed-demo-ab-003', 'TEXT', JSON_OBJECT('text', '对，重连后先用离线缓存预览，再做权威增量同步。'), '2026-12-02 09:02:45'),
    ('a0000000-0000-4000-8000-000000000004', @tenant_id, @conv_ab, 4, @bob_member_id, 'seed-demo-ab-004', 'TEXT', JSON_OBJECT('text', '收到，我下午把会话列表和虚拟滚动再压一遍。'), '2026-12-02 09:04:10'),
    ('a0000000-0000-4000-8000-000000000005', @tenant_id, @conv_ab, 5, @alice_member_id, 'seed-demo-ab-005', 'TEXT', JSON_OBJECT('text', '好，附件和已读回执也一起验证下。'), '2026-12-02 09:05:20'),
    ('a0000000-0000-4000-8000-000000000006', @tenant_id, @conv_ab, 6, @bob_member_id, 'seed-demo-ab-006', 'TEXT', JSON_OBJECT('text', '没问题，有问题我直接在群里同步。'), '2026-12-02 09:06:40')
ON DUPLICATE KEY UPDATE
    conversation_id = VALUES(conversation_id),
    seq = VALUES(seq),
    sender_member_id = VALUES(sender_member_id),
    msg_type = VALUES(msg_type),
    payload_json = VALUES(payload_json),
    created_at = VALUES(created_at);

INSERT INTO im_message
    (message_uuid, tenant_id, conversation_id, seq, sender_member_id, client_msg_id, msg_type, payload_json, created_at)
VALUES
    ('b0000000-0000-4000-8000-000000000001', @tenant_id, @conv_frontend, 1, @alice_member_id, 'seed-demo-fe-001', 'TEXT', JSON_OBJECT('text', '大家好，今天联调 Web 端和 Connect。'), '2026-12-02 10:00:00'),
    ('b0000000-0000-4000-8000-000000000002', @tenant_id, @conv_frontend, 2, @bob_member_id, 'seed-demo-fe-002', 'TEXT', JSON_OBJECT('text', '登录、会话列表已经能跑通了。'), '2026-12-02 10:02:15'),
    ('b0000000-0000-4000-8000-000000000003', @tenant_id, @conv_frontend, 3, @carol_member_id, 'seed-demo-fe-003', 'TEXT', JSON_OBJECT('text', '服务端同步接口我这边看日志是正常的。'), '2026-12-02 10:03:30'),
    ('b0000000-0000-4000-8000-000000000004', @tenant_id, @conv_frontend, 4, @dave_member_id, 'seed-demo-fe-004', 'TEXT', JSON_OBJECT('text', '我准备用两个账号测多端已读和离线消息。'), '2026-12-02 10:05:00'),
    ('b0000000-0000-4000-8000-000000000005', @tenant_id, @conv_frontend, 5, @alice_member_id, 'seed-demo-fe-005', 'TEXT', JSON_OBJECT('text', '记得用演示账号，密码统一 Test@123456。'), '2026-12-02 10:06:10'),
    ('b0000000-0000-4000-8000-000000000006', @tenant_id, @conv_frontend, 6, @bob_member_id, 'seed-demo-fe-006', 'TEXT', JSON_OBJECT('text', '收到，附件我最后再验。'), '2026-12-02 10:07:25'),
    ('b0000000-0000-4000-8000-000000000007', @tenant_id, @conv_frontend, 7, @carol_member_id, 'seed-demo-fe-007', 'TEXT', JSON_OBJECT('text', '群成员变更后记得刷新成员面板。'), '2026-12-02 10:08:40'),
    ('b0000000-0000-4000-8000-000000000008', @tenant_id, @conv_frontend, 8, @dave_member_id, 'seed-demo-fe-008', 'TEXT', JSON_OBJECT('text', '好，我列个验收清单发群里。'), '2026-12-02 10:09:55')
ON DUPLICATE KEY UPDATE
    conversation_id = VALUES(conversation_id),
    seq = VALUES(seq),
    sender_member_id = VALUES(sender_member_id),
    msg_type = VALUES(msg_type),
    payload_json = VALUES(payload_json),
    created_at = VALUES(created_at);

INSERT INTO im_message
    (message_uuid, tenant_id, conversation_id, seq, sender_member_id, client_msg_id, msg_type, payload_json, created_at)
VALUES
    ('c0000000-0000-4000-8000-000000000001', @tenant_id, @conv_product, 1, @alice_member_id, 'seed-demo-pd-001', 'TEXT', JSON_OBJECT('text', '本周需求评审定在周四下午三点。'), '2026-12-02 11:00:00'),
    ('c0000000-0000-4000-8000-000000000002', @tenant_id, @conv_product, 2, @dave_member_id, 'seed-demo-pd-002', 'TEXT', JSON_OBJECT('text', '我先把测试用例补上。'), '2026-12-02 11:05:30'),
    ('c0000000-0000-4000-8000-000000000003', @tenant_id, @conv_product, 3, @bob_member_id, 'seed-demo-pd-003', 'TEXT', JSON_OBJECT('text', '前端排期我更新到看板了。'), '2026-12-02 11:08:10')
ON DUPLICATE KEY UPDATE
    conversation_id = VALUES(conversation_id),
    seq = VALUES(seq),
    sender_member_id = VALUES(sender_member_id),
    msg_type = VALUES(msg_type),
    payload_json = VALUES(payload_json),
    created_at = VALUES(created_at);

INSERT INTO im_message
    (message_uuid, tenant_id, conversation_id, seq, sender_member_id, client_msg_id, msg_type, payload_json, created_at)
VALUES
    ('d0000000-0000-4000-8000-000000000001', @tenant_id, @conv_bc, 1, @bob_member_id, 'seed-demo-bc-001', 'TEXT', JSON_OBJECT('text', 'Carol，消息 seq 跳号在客户端怎么处理？'), '2026-12-02 13:00:00'),
    ('d0000000-0000-4000-8000-000000000002', @tenant_id, @conv_bc, 2, @carol_member_id, 'seed-demo-bc-002', 'TEXT', JSON_OBJECT('text', '只按 scannedThroughSeq 推进，不能因为跳号自己补拉。'), '2026-12-02 13:02:20'),
    ('d0000000-0000-4000-8000-000000000003', @tenant_id, @conv_bc, 3, @bob_member_id, 'seed-demo-bc-003', 'TEXT', JSON_OBJECT('text', '明白，那我把游标逻辑再检查一下。'), '2026-12-02 13:03:35'),
    ('d0000000-0000-4000-8000-000000000004', @tenant_id, @conv_bc, 4, @carol_member_id, 'seed-demo-bc-004', 'TEXT', JSON_OBJECT('text', '辛苦，有问题随时叫我。'), '2026-12-02 13:05:50')
ON DUPLICATE KEY UPDATE
    conversation_id = VALUES(conversation_id),
    seq = VALUES(seq),
    sender_member_id = VALUES(sender_member_id),
    msg_type = VALUES(msg_type),
    payload_json = VALUES(payload_json),
    created_at = VALUES(created_at);

INSERT INTO im_message
    (message_uuid, tenant_id, conversation_id, seq, sender_member_id, client_msg_id, msg_type, payload_json, created_at)
VALUES
    ('e0000000-0000-4000-8000-000000000001', @tenant_id, @conv_ac, 1, @alice_member_id, 'seed-demo-ac-001', 'TEXT', JSON_OBJECT('text', 'Carol，群成员缓存失效那块什么时候能好？'), '2026-12-02 14:00:00'),
    ('e0000000-0000-4000-8000-000000000002', @tenant_id, @conv_ac, 2, @carol_member_id, 'seed-demo-ac-002', 'TEXT', JSON_OBJECT('text', '已经好了，加人/移除后 Core 会删 Redis Key。'), '2026-12-02 14:03:20')
ON DUPLICATE KEY UPDATE
    conversation_id = VALUES(conversation_id),
    seq = VALUES(seq),
    sender_member_id = VALUES(sender_member_id),
    msg_type = VALUES(msg_type),
    payload_json = VALUES(payload_json),
    created_at = VALUES(created_at);

-- 会话水位与排序时间以实际消息为准
UPDATE im_conversation c
SET c.last_seq = (
        SELECT COALESCE(MAX(m.seq), 0)
        FROM im_message m
        WHERE m.tenant_id = c.tenant_id AND m.conversation_id = c.id
    ),
    c.updated_at = (
        SELECT COALESCE(MAX(m.created_at), c.created_at)
        FROM im_message m
        WHERE m.tenant_id = c.tenant_id AND m.conversation_id = c.id
    )
WHERE c.tenant_id = @tenant_id
  AND c.id IN (@conv_frontend, @conv_product, @conv_ab, @conv_ac, @conv_bc);

-- ---------------------------------------------------------------------------
-- 已读回执（V9：每条消息一行，read_members 为已读成员 ID 的 JSON 数组）
-- ---------------------------------------------------------------------------
INSERT INTO im_message_read_receipt (tenant_id, message_id, read_members)
SELECT m.tenant_id, m.id, JSON_ARRAYAGG(CAST(f.member_id AS CHAR))
FROM im_message m
JOIN (
    SELECT 'seed-demo-ab-001' AS client_msg_id, @bob_member_id AS member_id
    UNION ALL SELECT 'seed-demo-ab-003', @bob_member_id
    UNION ALL SELECT 'seed-demo-ab-005', @bob_member_id
    UNION ALL SELECT 'seed-demo-fe-001', @bob_member_id
    UNION ALL SELECT 'seed-demo-fe-001', @carol_member_id
    UNION ALL SELECT 'seed-demo-fe-001', @dave_member_id
    UNION ALL SELECT 'seed-demo-fe-005', @bob_member_id
    UNION ALL SELECT 'seed-demo-fe-005', @carol_member_id
    UNION ALL SELECT 'seed-demo-fe-002', @alice_member_id
    UNION ALL SELECT 'seed-demo-fe-007', @alice_member_id
    UNION ALL SELECT 'seed-demo-fe-008', @alice_member_id
    UNION ALL SELECT 'seed-demo-pd-001', @bob_member_id
    UNION ALL SELECT 'seed-demo-pd-001', @carol_member_id
    UNION ALL SELECT 'seed-demo-pd-001', @dave_member_id
    UNION ALL SELECT 'seed-demo-bc-001', @carol_member_id
    UNION ALL SELECT 'seed-demo-bc-003', @carol_member_id
    UNION ALL SELECT 'seed-demo-ac-001', @carol_member_id
    UNION ALL SELECT 'seed-demo-pd-002', @alice_member_id
) f ON f.client_msg_id = m.client_msg_id
WHERE m.tenant_id = @tenant_id
GROUP BY m.tenant_id, m.id
ON DUPLICATE KEY UPDATE read_members = VALUES(read_members);

-- ---------------------------------------------------------------------------
-- 校验输出
-- ---------------------------------------------------------------------------
SELECT @tenant_id AS tenant_id,
       @alice_member_id AS alice_member_id,
       @bob_member_id AS bob_member_id,
       @carol_member_id AS carol_member_id,
       @dave_member_id AS dave_member_id;

SELECT COUNT(*) AS demo_message_count
FROM im_message
WHERE tenant_id = @tenant_id;

SELECT COUNT(*) AS demo_read_receipt_count
FROM im_message_read_receipt
WHERE tenant_id = @tenant_id;
