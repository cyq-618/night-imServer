# night-imServer — AGENTS.md

面向企业客户的多租户 SaaS IM 服务端。Java 17 · Spring Boot 3.3.x · Maven 多模块。

- 唯一权威设计：`tob_im_architecture_design_reviewed_2026-11-28.md`；与它冲突时先停下报告，不要改代码。
- 阅读顺序：本文件 → 改动模块的 `AGENTS.md` → 设计文档对应章节。
- 能自动检查的规则不在这里重复：`common/src/test/java/com/nightim/common/guard/` 下的守卫测试已覆盖字段注入、控制台输出、裸线程池与无界队列、`@Transactional` 位置、唯一键、已读表形状、禁副本表、命令 14、禁 Spring Cloud、迁移命名、yaml 明文密钥 / 内网 IP、日志字符串拼接、模块依赖方向。GitHub Actions 暂时停用，配置保留在 `.github/workflows/ci.yml.disabled`。

## 判断性铁律（自动化抓不到，必须遵守）

1. `tenant_id` 只能来自认证上下文，不接受前端传入；缓存 Key、事件、文件凭证也要带租户维度。
2. 一次发送从生成 `client_msg_id` 到最终成功，所有重试复用同一个 UUID；只有新发送才生成新 UUID。
3. `seq` 会话内单调递增、允许跳号；任何断言或补洞逻辑都不得假设连续。
4. 持久化 ACK / 投递 ACK / 客户端接收 ACK / 已读回执四种语义不得混用；只有 MySQL 提交后才算持久化。
5. `im_message` 只存一份权威正文，群副本不入库。
6. 已读是每消息一行 `read_members` JSON；`last_read_seq` 只做未读水位，不是设备同步游标，也不能替代逐消息已读事实。
7. 同步游标按 `device_id + conversation_id` 由客户端持有；seq 不连续不等于消息丢失，客户端不得自行补拉。
8. 数据库事务内不得发起网络调用（gRPC / MQ / 外部服务）；MQ 发布在提交后、事务外尽力而为。
9. Message 决定“发给谁”，Dispatch 决定“怎么送达”；Dispatch 不查群成员表，也不重新计算接收人。
10. Netty EventLoop 上禁止阻塞；Presence 注册 / 续期 / 清理必须按 `connection_id` 条件操作，禁止按 `device_id` 直接 `DEL`。
11. 实体不直接作 Controller 返回值，转 DTO / `record`；日志不打印消息正文、手机号、token、完整请求体。
12. 新增方法写 1–2 句中文 Javadoc 说明用途与边界；行为变了同步改注释。

## 未定案：不要自己实现

- Redis 预占发号；Outbox / RocketMQ 事务消息 / 持久化待发布表；Redis `SETNX` 幂等占位
- 会话级变更事件表 / `event_seq`；群成员版本号 / `join_seq` / `leave_seq`
- 消息表分区、分库分表
- Spring Cloud 全家桶；额外拆微服务（第一阶段固定 5 个部署单元）

已批准例外：Elasticsearch 只做消息 / 附件元数据搜索，放在 Message 内；Nacos 只做注册 / 发现，不引入 Spring Cloud，不做配置中心。

## 完成标准

- 提交前跑 `.\mvnw.cmd -pl <改动模块> -am verify`；CI 会跑全量 `clean verify`、Error Prone 与 Spotless。
- 没实际跑过的测试不得声称通过；跳过、环境没起要明说。
- 涉及表结构、`client_msg_id`、`seq`、ACK 语义、WebSocket 协议、副本 / 可见性的改动，必须写明影响面。

## 索引

- 设计文档：`tob_im_architecture_design_reviewed_2026-11-28.md`
- WebSocket 协议：`docs/api/websocket-protocol.md`
- 前端 / Android：`docs/frontend/`
- 监控、备份与部署：`deploy/`
