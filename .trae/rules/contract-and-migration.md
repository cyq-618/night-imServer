---
alwaysApply: false
globs: **/*.sql,**/*.proto,docs/api/**
---

# 契约与迁移（只在改 SQL / proto / 协议文档时生效）

- 迁移脚本**只新增，不改已执行过的文件**；放 `deploy/migration/`，命名 `V{n}__{描述}.sql`，需可回滚。
- 改 `.proto` 之后必须重新生成代码，**不手改** `target/generated`、`**/proto/gen/**` 等生成物。
- 任何协议字段变更，回复里先写清三件事：**改了哪个字段 / 影响哪些服务和客户端 / 怎么兼容**，确认后再改。
- 协议以 `common/src/main/proto/**` 和 `docs/api/websocket-protocol.md` 为准；未定稿前不要自行新增字段。
