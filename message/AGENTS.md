# message/ — 幂等、seq、权威正文与群副本

> 仅在本目录生效。**全系统最容易出错的模块**：发消息的幂等、seq、事务顺序一旦改错就是数据事故。

## 必须（语义约束，代码看不出来）

- **幂等**：唯一约束是 `UNIQUE(client_msg_id)`（已由 `RepositoryGuardTest` 固化）；冲突时回滚整个事务，再查原记录校验 `tenant_id + sender_member_id`；重复响应不返回原 `message_id/seq`，只回 `client_msg_id`；只有 `UNIQUE(client_msg_id)` 冲突才算幂等，其他唯一键冲突不得当成功。
- **seq**：锁会话行 → `last_seq+1` → 插正文 → 更新摘要 → 提交；seq 单调、允许跳号（回滚空号可接受）；提交成功才回 ACK，MQ 发布在事务之后。
- **重试**：只对死锁(1213)/锁等待(1205) 重试**整个事务**，最多 2 次；COMMIT 结果不确定先查主库按 `client_msg_id` 确认，不读从库、不换 ID。
- **群副本**：副本不入库，按会话成员展开（排除发送者）后发 MQ；大群按 `fanout-shard-size` 分片。
- **缓存**：群成员缓存只给接收人展开用，**权限必须查 MySQL `countMember`**；失效在事务提交后删 Key，TTL 兜底回填竞态；单聊不缓存。
- **已读/未读**：已读回执 V9（一行/消息 + `read_members` JSON）；`unread = max(last_seq - last_read_seq, 0)`，水位只做红点、不做同步游标、不替代逐消息已读。
- **附件**：只存元数据，`PENDING→BOUND` 与发消息同事务绑定；内容在对象存储，事务内不 HEAD 对象存储。
- **撤回**：不物理删、不改 seq；重复撤回幂等返回首次时间。

## 部署陷阱（一定要看）

- 已读回执 V9、未读水位 V8、撤回 V7 未在开发 MySQL 执行，**先跑迁移再部署**。
- `management.health.elasticsearch.enabled` 必须保持 `false`，否则 ES 故障会把 Message 标记 DOWN 被 LB 摘除。
- `nightim.message.mq.enabled` 默认 `true`（实时推送是核心能力），本地无 RocketMQ 才显式关。
- 真实 MinIO / RocketMQ / 已读 MQ 端到端未验证；ES 单节点、单 shard、无副本。
