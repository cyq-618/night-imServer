# message/ — 幂等、seq、权威正文与群副本

> 仅在本目录生效。设计依据：§7、§8、§9.2、§22.1-E。**这是全系统最容易出错的模块，改动前先读完整章节。**

## 职责

- 接收 Connect 的 gRPC `SendMessage`；校验发送者身份与会话权限。
- `client_msg_id` 幂等；会话 `seq` 分配；权威正文落库；会话摘要（最后消息 / `last_seq`）更新。
- MySQL 提交后返回持久化 ACK；**事务外**尽力发布 `MessageCreated` 到 RocketMQ。
- 群模块：从群成员缓存展开成员（**排除发送者**），按分片复制副本，**不入库**，直接 publish 给 Dispatch。
- 对外提供设备增量同步、已读回执、附件、撤回、ES 搜索的内部 HTTP 能力。

## 事务与 seq 基线

1. `client_msg_id` 前置查询只作快速命中，**不作并发正确性保障**。
2. 锁会话序号记录 → 分配 `last_seq + 1` → 插入正文 → 更新摘要 → 提交。
3. seq 单调递增、**允许跳号**（回滚或并发产生空号可接受）。
4. 提交成功后才回 ACK；MQ 发布在事务之后。

## 幂等

- 约束是 `UNIQUE(client_msg_id)`，全系统全局唯一，不按租户/发送人/会话分范围。
- 命中唯一键冲突：**回滚整个事务**（含 seq 分配与摘要更新），再查原记录校验 `tenant_id` + `sender_member_id`。
- 重复请求响应**不得返回原始 `message_id` 或 `seq`**，只返回幂等状态与客户端原 `client_msg_id`；身份不匹配返回通用冲突错误。
- 只有确认冲突来自 `UNIQUE(client_msg_id)` 才能按幂等处理；其他唯一键冲突不得当成功。
- 不做 Redis `SETNX` 幂等占位，不做请求正文比对 / Hash 校验。

## 重试

- 仅对死锁(1213) / 锁等待超时(1205) 重试**完整事务**，最多 2 次尝试（首次 + 1 次），重试前短随机退避。
- 锁等待超时必须先整事务回滚再从头执行，不得只重试末条 SQL。
- COMMIT 结果不确定：先查主库按 `client_msg_id` 确认；查到返回幂等状态，查不到才用同一 ID 重试。**不读从库判断、不换 ID。**

## 禁止

- 事务内发起任何网络调用（gRPC / MQ / 外部服务）。
- 把 Redis 当消息历史唯一权威；用 Redis 预占发号（候选方案，未批准）。
- 新建 `im_message_delivery` / `im_message_recipient` / `im_message_outbox`。
- 在事务内复制 N-1 份群消息入库。

## 群成员热点缓存

- Key：`nightim:cache:group-members:v1:{tenant_id}:{conversation_id}`；值为按 `member_id` 升序的逗号分隔成员 ID，**包含发送者**，展开副本时过滤。
- 读路径：`GroupMemberCache` 只服务 GROUP 会话；Cache Aside，命中直接返回，未命中查 `im_conversation_member` 后 `SET EX`（默认 60 秒，`NIGHT_IM_GROUP_MEMBER_CACHE_TTL_MS`）。
- Redis 读/写失败、值损坏、缓存关闭都回源 MySQL；告警按 30 秒节流，发送链路不因缓存失败中断。
- 失效：Core 在加人/移除/退群/解散事务**提交后**删除同一 Key；TTL 兜底失效失败与"回填覆盖删除"的竞态。
- 发送权限校验仍查 MySQL `countMember`，缓存只用于接收成员展开，**不得用于权限判断**。
- 单聊不缓存；Dispatch 仍禁止查询群成员表。

## 当前能力与边界

### 发送入口

- 服务：`im.message.v1.MessageService/SendMessage`，端口 `9090`（`NIGHT_IM_MESSAGE_GRPC_PORT` 可覆盖）。
- `tenant_id / sender_member_id / device_id` 由 Connect 从 JWT 上下文填充，Message 不信任客户端自报。
- 业务结果走响应 `status`：`OK` / `DUPLICATE` / `REJECTED` / `RETRYABLE`，不抛成 gRPC 传输错误。
- 消息类型：`TEXT` 必须有 text 且 `file_id` 为空；`IMAGE/FILE/VOICE` 必须有 `file_id` 且 text 为空。

### 群聊分片扇出

- 接收成员按 `nightim.message.mq.fanout-shard-size`（默认 200）切片，一片一条 MQ 事件。
- `copyId`：群聊 `message_uuid|G|shardIndex`，单聊 `message_uuid|S|shardIndex`；事件携带 `targetMemberIds`，并保留片内首个 `targetMemberId` 兼容旧 Dispatch。
- 副本不入库；MQ 默认关闭（`nightim.message.mq.enabled=false`），关闭时直接跳过成员展开与查询，发布失败或线程池满只记录日志，不影响持久化 ACK。
- 会话类型随 `PersistedMessage` 从发送事务透传，提交后扇出不再回查会话表。

### 设备增量同步

- 内部接口（复用 Message HTTP 8084，只供 Gateway 调用）：
  - `GET /internal/v1/tenants/{tenantId}/sync/conversations`
  - `GET /internal/v1/tenants/{tenantId}/sync/conversations/{conversationId}/messages?afterSeq=&limit=`
  - `GET /internal/v1/tenants/{tenantId}/sync/offline/conversations/{conversationId}?afterSeq=&limit=`
- 身份：`tenantId` 来自路径，`X-Actor-Member-Id` / `X-Device-Id` 由 Gateway 注入；每次校验 `im_conversation.status='ACTIVE'` 与 `im_conversation_member`。
- 游标由客户端按 `device_id + conversation_id` 持有，服务端无状态；**未创建 `im_device_sync_cursor`**。
- 分页默认 100 / 上限 200；取 `limit + 1` 判断下一页；页满时 `scannedThroughSeq` 推进到本页最后一条，未满时推进到查询前的 `last_seq`。
- 允许 seq 跳号，客户端不得因可见 seq 不连续自行补拉；结果不按发送者过滤，本人消息也会同步到其他设备。
- 离线缓存读只是快速预览，Redis 故障返回空，权威补齐仍走 MySQL 同步。

### 已读回执

- 表 `im_message_read_receipt`（V9，脚本已提供）：`PRIMARY KEY(tenant_id, message_id)`，`read_members JSON` 存已读成员 ID 数组；V5 旧表归档为 `im_message_read_receipt_v5_legacy`；不再有 `recipient_member_id` / `read_at` 逐行；`message_id` 是 `im_message.id` 数值主键。V9 尚未在开发 MySQL 执行，**必须先执行 V9 再部署**。
- **已读上报改版已实现（2026-12-08，待 MQ 联调）**：WS 命令 17 → Connect 直投 MQ `im-read-receipt`（key=`tenantId:senderId`）→ Message 消费端校验后推进水位、事件进内存 buffer，按 60s/500 条攒批落库；HTTP 上报路径保留过渡。配置见 `nightim.message.read-receipt.*`，默认 `enabled=false`。
- 消费端职责：校验（消息存在、senderId 与消息表一致、会话 ACTIVE、读者是成员、非本人）→ 立即推水位（红点不等窗口）→ 名单进 buffer 按 (tenantId,senderId) 分组；flush 一个事务内按消息 `SELECT ... FOR UPDATE` 后做 Set 并集写回；幂等靠批内 Set 与 JSON 并集去重，**不建独立幂等表**。
- **与规格的已知差异**：PushConsumer 在事件入 buffer 后即返回 `CONSUME_SUCCESS`，不是 flush 成功后才 ACK；只有缓冲达到 `flush-max-events` 时才同步 flush。因此进程崩溃可能丢失尚未 flush 的事件（客户端已收到 ACK）；定时 flush 失败会把快照放回缓冲重试。彻底满足“flush 后 ACK”需要改拉取消费或阻塞式延迟 ACK，当前未做。
- HTTP 上报（过渡）：`POST /internal/v1/tenants/{tenantId}/conversations/{conversationId}/read-receipts` 仍按消息同步逐条落库（`INSERT IGNORE` / `JSON_CONTAINS` 条件追加），供旧客户端使用。
- 查询返回 `readCount + memberIds`，由 `read_members` 解析得到；不返回未读名单，也不提供逐用户 `read_at` 或分页。

### 未读水位与红点

- 表 `im_conversation_read_cursor`（V8）：`UNIQUE(tenant_id, conversation_id, member_id)`，`KEY(tenant_id, member_id)`；`last_read_seq` 是成员级已读水位。
- 水位只服务未读数/红点：`unreadCount = max(conversation.last_seq - last_read_seq, 0)`，`hasUnread = last_seq > last_read_seq`；允许 seq 跳号造成少量偏差，**不替代 `im_message_read_receipt` 的逐消息已读成员数组，也不作设备同步游标**。
- 推进时机：已读回执上报后推进到本批有效消息（非发送者、同会话）的最大 seq；发送者发送消息时在同一事务内把本人水位推进到新 seq，避免自己的消息在其他设备产生红点。
- 内部接口：`GET /internal/v1/tenants/{tenantId}/unread`（`X-Actor-Member-Id`）；`POST /internal/v1/tenants/{tenantId}/conversations/{conversationId}/read` 把水位推进到当前 `last_seq`，新到达消息仍算未读。
- 新成员没有水位记录按 0 处理，历史消息算未读；如需"入群不红点历史"，由 Core 在加人后初始化水位（当前未做）。
- **V8 尚未在开发 MySQL 执行，真实 MySQL 用例未跑**；滚动升级必须先执行 V8 再部署 Message。

### 附件

- 表 `im_attachment`（V6）：`file_id CHAR(36)` 服务端生成，`status=PENDING/BOUND`，`UNIQUE(tenant_id, file_id)`；内容只存 S3 兼容对象存储。
- 上传：`POST /api/v1/attachments/upload-credentials` → 生成 `attachments/{tenantId}/{fileId}` 与 PUT 预签名 URL（默认 15 分钟、单文件 100 MB）；下载 URL 默认 10 分钟。
- 绑定：发送消息时在同一事务内 `UPDATE ... SET status='BOUND' WHERE status='PENDING'`，0 行抛 `40905` 并回滚 seq/正文；幂等重试先命中 `client_msg_id`，附件已 BOUND 仍返回 DUPLICATE。
- `payload_json` 只存 `{text}` 或 `{fileId,fileName,fileSize,contentType,checksum}`；MQ 事件、离线副本、同步结果带可空附件字段，旧事件缺字段按 null/0 兼容。
- 限制：事务内不 HEAD 对象存储；`fileSize` 是客户端声明值，PUT 不强制 `content-length`；无附件删除/保留期/病毒扫描/缩略图；一条消息最多一个附件。

### 撤回

- V7：`im_message.recalled_at / recalled_by_member_id` 与 `(tenant_id, conversation_id, recalled_at)` 索引。
- `POST /api/v1/messages/{messageId}/recall`：发送者本人默认 2 分钟（`PT2M`），群主/管理员默认 24 小时（`PT24H`）撤回群内他人消息；权限按 `im_group_member.role_code=OWNER/ADMIN`。
- 重复撤回幂等返回首次时间；错误码 `40307 MESSAGE_RECALL_FORBIDDEN / 40906 MESSAGE_RECALL_EXPIRED`；不物理删除、不改 seq。
- 事务提交后发布 `MessageRecalledEvent` 到 `im-message-recalled`；Dispatch 用独立消费组只推在线设备、不写离线副本。
- 补偿：`GET /api/v1/sync/conversations/{conversationId}/recalls?afterRecalledAt=&limit=`；同毫秒边界回退 1ms 可重复返回，按 `messageId` 幂等；同步结果增加 `recalled / recalledAt`，已撤回消息不返回正文与附件引用。

### ES 搜索

- 索引 `nightim_message_v1`（单 shard、0 副本）：只存消息派生字段与附件元数据，**不解析文件内容**，不是权威存储。
- `file_name` 主字段用配置 analyzer（默认 standard），另有 `parts` 子字段（按非字母数字切分 + lowercase），解决 `report.pdf` 搜 `report` 命不中的问题。
- 写入：发送/撤回在事务提交后提交到单线程 `messageSearchExecutor`（队列 1000、AbortPolicy），同消息的索引与撤回更新有序；失败只告警。
- 查询：`POST /api/v1/search/messages`，至少一个真正过滤条件；权限先经 `im_conversation_member` + ACTIVE 收敛；排序 `created_at desc, seq desc, message_uuid asc`，`search_after` 游标仅在页满时返回。
- 重建：`POST /internal/v1/tenants/{tenantId}/search/reindex`，按会话 + seq 分批（默认 200 / 上限 500）；失败时 `scannedThroughSeq` 停在原 cursor，必须用原 `afterSeq` 重试。
- **必须保持 `management.health.elasticsearch.enabled=false`**：否则低层 `RestClient` 会被 Actuator 当健康检查，ES 故障会把 Message 标记 DOWN 并被 LB 摘除。

## 验收（改动必跑）

1. 幂等重放：同 `client_msg_id` 重复提交，只出一条消息、只分配一个 seq。
2. seq 并发：同会话并发写入单调且不重复（允许跳号，**不要断言连续**）。
3. 事务回滚：唯一键冲突/异常回滚后无半成品消息，空洞可接受。
4. 涉及对应能力时补跑：`MessageSendMySQLIT`、`MessageMqPublishIT`、`MessageSyncMySQLIT`、`MessageReadReceiptMySQLIT`、`MessageAttachmentMySQLIT`、`MessageRecallMySQLIT`、`MessageSearchElasticsearchIT`。

## 已知限制 / 未验证

- V7 尚未在开发 MySQL 执行；撤回的 HTTP + MQ + WS + 补偿端到端未验证；附件下载未因撤回阻断。
- 真实 MinIO 直传/下载未实测（本机无 Docker/MinIO），只用真实 `S3Presigner` 离线校验。
- 已读回执 V9 后按消息一行增长，不再按“消息 × 成员”放大；仍无保留期/分区，未读名单不可得。
- 无服务端主动水位巡检（当前由客户端拉取）；发送者其他设备无实时回声，靠同步补齐。
- ES 单节点、单 shard、无副本；未做附件内容抽取、IK 分词、搜索限流/审计、生产容量评估。
