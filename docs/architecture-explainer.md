# night-imServer 架构说明

> 面向首次接触本项目的资深工程师。读完你应该能带着一个可靠的心智模型进入代码库，知道每个模块「为什么存在、边界在哪、动了它会牵动什么」。
>
> 本文是设计文档 `tob_im_architecture_design_reviewed_2026-11-28.md`（107 KB 的定案稿）与真实代码的对齐说明。设计文档是唯一权威，代码是它的落地方案；两者冲突时以设计文档为准，先停下来报告，不要改代码。

---

## 0. 一句话概括

这是一个**面向企业客户的多租户 SaaS 即时通讯（ToB IM）服务端**，Java 17 + Spring Boot 3.3.x + Maven 多模块。它把「消息从 A 发到 B 的所有设备」这一件事，拆成四个各司其职的部署单元，用 MySQL 当唯一权威、RocketMQ 当实时通知、Redis 当路由和缓存、Netty 当长连接。

规模基线（规划值，非已压测事实）：800+ 租户、13 万注册用户、峰值 DAU 2.5 万、日 100 万条消息、约 2.6 万条 WebSocket 长连接、上行 200 QPS（压测目标 300）。

---

## 1. 先建立最核心的心智模型

IM 后端和普通 CRUD 服务最大的差别，不在技术栈，而在**几个贯穿始终的语义区分**。读任何一段代码前，先记住下面三组区分，否则很容易把代码「读懂」却「理解错」。

### 1.1 一条消息有三个「数量」

- **原始消息**：用户发了多少条。日 100 万。
- **逻辑接收者**：这条消息应该投递给多少人。群消息一条要投给 N 个人。
- **实际设备推送**：每个接收者有多少台设备在线，每台都要推一次。

三者不是一回事。日均逻辑投递量是 1500 万次，是原始消息量的 15 倍——这就是为什么「投递」需要独立成一个服务（Dispatch），而不是塞进写消息的服务里。

### 1.2 四种 ACK，别混用

| 语义 | 含义 | 谁产生 |
|---|---|---|
| 持久化 ACK | 消息已写入 MySQL 并提交 | Message 服务 |
| 投递 ACK | 某 Connect 节点接受了推送请求 | Dispatch → 记录 |
| 客户端接收 ACK | 客户端收到并按协议处理了 | 客户端上报 |
| 已读回执 | 用户实际读完了 | 客户端阅读行为触发 |

关键点：**只有 MySQL 提交后才算持久化**。客户端发消息后，服务端只有在消息落库成功后才回「发送成功」，绝不提前告诉用户「发成功了」。反过来说，投递 ACK 和「写进 Channel」都**不等于**用户已读——已读是独立的、成员维度共享的业务状态。

### 1.3 「发给谁」和「怎么送」是两件事

这是整个系统最重要的职责边界，写进设计文档的铁律第 9 条：

> **Message 决定「发给谁」，Dispatch 决定「怎么送达」。**

Message 服务在发送时就把「这条群消息要投给哪几个成员」算好，把结果**直接塞进消息事件里**发给 Dispatch。Dispatch 拿到后只做机械的事：查这些成员哪些设备在线、按 Connect 节点聚合、批量推送。**Dispatch 不查群成员表，不重新计算接收人**——它连「群」是什么都不关心。

理解这条边界，你就理解了为什么 Dispatch 的代码里只有「路由、聚合、推送、写离线」，没有一行群成员业务逻辑。

---

## 2. 四个服务：各是什么、边界在哪

代码仓库是 Maven 多模块，根 `pom.xml` 声明了 5 个模块，其中 4 个是部署单元，1 个是共享库：

```
common    共享代码：proto 定义、事件模型、Presence/Cache Key、异常、指标、Nacos 封装
gateway   HTTP 入口 + 登录认证 + 限流（含 Auth，第一阶段合并部署）
message   租户/账号/组织/群组/会话 领域业务（原 core 已并入）+ 消息接入、幂等、seq、权威落库、群成员展开（全系统最易出错的模块）
dispatch  消费 MQ 事件、在线路由、批量推送、离线消息
connect   Netty/WebSocket 长连接
```

模块依赖方向是单向的：**common 在最底层，被所有模块依赖，禁止反向依赖任何业务模块**（有 ArchUnit 测试在字节码层强制校验）。

### 2.1 Gateway — 门户，但不是反向代理

- 职责：登录、账号密码校验、JWT 签发/验签、access token 30 分钟 + refresh 7 天轮换、HTTP API 路由、按 IP 限流。
- 一个容易被误解的点：**Gateway 不是反向代理**。TLS 卸载和分流由 Nginx/云 LB 完成，WebSocket 从 LB 直连 Connect，根本不经过 Gateway。Gateway 只承接 HTTP 业务 API。
- 它不碰消息持久化、不碰群成员事务、不碰 seq 分配、不碰长连接生命周期。它从 token 解析出 `user_id / tenant_id / tenant_member_id / device_id / role` 这份「可信身份上下文」，再用 `X-Actor-Member-Id` / `X-Device-Id` 请求头传给下游 Message。
- 一条铁律：**`tenant_id` 绝不信任前端传入，只从认证上下文取**。所有租户隔离都建立在这条上。

### 2.2 Message — 领域业务 + 消息权威写入（全系统最易出错的模块）

Message 承载两块职责：原 Core 领域（租户、用户、租户成员、部门、组织、群组、会话这些「业务实体」的 CRUD 和权限）与消息权威写入路径。原独立 Core 服务已合并进 Message，代码边界保留 `com.nightim.core.*` 包名，单端口 8084。

原 Core 领域的一个关键设计决策：**「登录账号」和「员工身份」分开建模**——全局 `User`（登录主体）关联一个或多个 `TenantMember`（在某个租户里的身份）。这是 ToB 多租户的常见坑，混成一张表后面会很难改。

这是消息的**唯一权威写入路径**。它的职责一句话：把一个「发送」请求变成一条权威落库的消息，并触发投递。细分如下：

1. **幂等**：客户端生成全局唯一的 `client_msg_id`（UUID），同一次发送的所有重试复用同一个 ID。数据库用 `UNIQUE(client_msg_id)` 做最终并发仲裁。命中冲突时回滚整个事务、校验租户和发送者、只返回幂等状态（**不返回原 `message_id` 或 `seq`**）。
2. **seq 分配**：会话内 `seq` 单调递增、**允许跳号**。当前可靠基线是「MySQL 事务内分配」——锁会话序号行 → `last_seq + 1` → 插正文 → 更新摘要 → 一起提交。同一会话靠行锁保证不重复。
3. **权威落库**：`im_message` 只存一份正文。群消息**不复制 N-1 份入库**（这是和很多 IM 实现的关键差异，详见 §4）。
4. **提交后尽力发布**：MySQL 提交后，**在事务外**尽力发一条 `MessageCreated` 事件到 RocketMQ。事务内绝不发网络调用（铁律第 8 条）。

Message 里有一个 `MessageSendService`，是发送编排的入口，代码结构很清晰：校验 → 幂等前置查询 → 完整事务 → 冲突/死锁/COMMIT 不确定三类异常分别处理。建议把它作为读懂消息链路的起点。

### 2.3 Dispatch — 纯投递，不含业务

Dispatch 消费 RocketMQ 事件，做四件事：读事件里带的目标成员 → 查这些成员的在线设备（Redis Presence）→ 按 Connect 节点聚合 → 批量 gRPC 推送。离线或不可达的设备，写「设备维度离线消息」。

它的铁律是「绝对不做」：不查 `im_group_member`、不解析群角色、不重新计算接收人、不做权威持久化、不修改 `im_message`。它的幂等靠进程内 `copy_id` 去重（10 万条 LRU），因为 RocketMQ 是「至少一次」投递。

### 2.4 Connect — 长连接，跑的是 EventLoop

Connect 是 Netty/WebSocket 长连接层。它和普通 HTTP 服务资源模型完全不同——长期持有大量 Channel、关注 EventLoop 和 Direct Memory，而不是请求线程池和 SQL。

- 首帧 `AUTH` 用 JWT **本地验签**（RS256，用 Gateway 的公钥，不需要回源问 Gateway）。
- **EventLoop 上禁止阻塞**：DB 访问、同步 RPC、大文件 IO 一律不许直接在里面做，异步 gRPC 用 future 回调。
- Presence 的注册、续期、清理**必须按 `connection_id` 做条件操作**（Lua 比较后再删/续），禁止按 `device_id` 直接 DEL——否则旧连接延迟断开会误删新连接的路由（铁律第 10 条）。
- 慢客户端有背压保护：写缓冲超过高水位直接断开，避免拖垮 EventLoop。

---

## 3. 一次发送的完整链路（端到端走一遍）

这是把前面所有模块串起来的关键。假设 A 在群里发一条消息：

```
A 的客户端
  → WebSocket（二进制 Protobuf 帧，子协议 im.v1.protobuf）
  → Connect：首帧 AUTH 已绑定身份；SEND_MESSAGE 帧校验后，异步 gRPC 转给 Message
  → Message：幂等前置查询 → 锁会话行分配 seq → 插正文 → 更新摘要 → COMMIT
      → 回 Connect「持久化 ACK」，Connect 回客户端 SEND_ACK（此刻才显示"已发送"）
      → 事务外异步：群模块从群成员缓存展开成员（排除发送者），按分片发 MessageCreated 事件
  → RocketMQ（至少一次投递）
  → Dispatch：按 copy_id 去重 → 逐成员查在线设备 → 按 Connect 节点聚合 → PushBatch
  → 各 Connect：校验 connection_id + 身份一致 → 写入 Channel → 推给 B 的每台在线设备
  → 离线设备：Dispatch 写「设备维度离线副本」，B 上线后增量同步补齐
```

**几个必须刻进脑子的点：**

- MQ 发布失败、进程在 COMMIT 后崩溃，都**不回滚已落库的消息**。消息已经可靠存在 MySQL 里，接收端靠「会话最新 seq 水位检查」发现漏掉的范围，再凭会话资格从权威正文补齐。这就是「方案 C」的核心取舍：用少量实时性损失，换一个简单得多的写入链路（不建 Outbox、不用事务消息）。
- seq 允许跳号，客户端**不能**因为自己看到的 seq 不连续就认定丢消息、自行补拉。是否需要补拉，由服务端根据会话权威正文和扫描水位判断。
- 发送者本人不生成群接收副本，但**发送者的其他设备**（比如手机）仍要收到自己发的这条消息——走设备推送或离线同步补齐，靠 `client_msg_id` 和本地乐观消息归并去重。

---

## 4. 群消息的存储模型（本项目最反直觉的设计）

很多 IM 系统给「群消息 + 每个成员」建一张接收关系表，或者把消息复制 N 份入库。**本项目不这么做。**

核心思路是「**权威正文一份入库 + 发送时展开副本、副本不入库**」：

1. `im_message` 只存一条消息的权威正文和它的会话 `seq`，这是唯一的历史。
2. 发送时，Message 的群模块从群成员缓存（`nightim:cache:group-members:v1:{tenant}:{conversation}`）展开接收成员（排除发送者），给每个成员**全量复制一份副本**，副本标识 `message_uuid|G|成员uid`（分片时是 `|G|shardIndex`）。
3. 副本**不写 MySQL**，直接塞进 MQ 事件发给 Dispatch。副本本身 = 「这条消息发给谁」，不需要单独的「成员维度接收记录」表。
4. 在线成员实时推，离线成员写设备维度离线副本（也是可丢缓存，可从权威正文回源重建）。

**为什么这么设计？** 因为消息量是「原始消息数」，但传统方案会把它放大成「成员维度记录数」。若平均群 57 人，100 万条消息会变成几千万甚至上亿行接收记录。本项目把这种放大限制在「可丢的离线缓存」里，MySQL 只存一份正文。这是从腾讯云开发者文章《群消息的存储与分发设计》得到的启发。

**代价是**：精确的「某条消息哪些人已读、哪些人未读」需要发送时刻的成员快照，而这份快照当前没落库。所以系统能精确回答「已读成员是谁」（来自独立的已读回执表 `im_message_read_receipt`，每条消息一行、`read_members` JSON 数组），但「未读名单」当前**不可得**——这是设计文档里明确标注的已知缺口。

**历史可见性**走「资格式」规则：成员只要属于这个会话，就能拉取该会话的权威消息（凭 `conversation_id` 查 `im_message`）。新成员默认可见全部历史，不做「仅见进群后消息」的开关。这跟钉钉/飞书/企业微信一致。

---

## 5. 多端与同步：设备级 vs 成员级

这是又一个容易绕晕的地方，务必分开：

- **设备级**：在线状态、投递、接收、离线副本、同步游标——**每台设备各自独立**。PC 收到消息不代表手机收到。同步游标按 `device_id + conversation_id` 由客户端持有，服务端无状态。
- **成员级**：已读状态——在成员的**多台设备之间共享**。PC 上读了，服务端更新成员级已读回执，再同步到手机。

对应地，「已读」和「设备同步」是两套完全不同的机制：
- 已读 = 逐消息、逐成员的事实，落在 `im_message_read_receipt`。
- 同步游标 = 设备已经「扫描到」的位置，不是「收到了这个范围内每一条消息」。`last_read_seq` 只是未读水位（算红点用的），**不是**设备同步游标，也**不能**替代逐消息已读事实。

---

## 6. 多租户隔离：贯穿每一层

租户隔离不是「加个 tenant_id 字段」那么简单，它渗透到四个地方（铁律第 1 条）：

1. **来源**：`tenant_id` 只能来自认证上下文，绝不接受前端传入。
2. **查询**：所有业务查询带 `tenant_id` 条件，唯一索引和组合索引保护租户边界。
3. **缓存 Key**：`nightim:presence:{tenant}:{member}:{device}`（V1 单设备）与 `nightim:presence:v2:{tenant}:{member}`（V2 成员级 Hash）这类 Key 都带租户维度。
4. **文件与事件**：文件访问凭证、搜索索引、消息事件都带租户维度。

禁止跨租户私聊、建群、邀请成员。跨租户访问必须被拒绝，且能查到审计日志。

---

## 7. 数据存储的分工

| 存储 | 角色 | 丢了会怎样 |
|---|---|---|
| **MySQL** | 唯一权威：用户、组织、群、会话、消息正文 | 不可丢 |
| **RocketMQ** | 实时通知 + 分发触发（不是持久化） | 实时推送暂时中断，靠同步补齐 |
| **Redis** | Presence 路由、群成员/会话热点缓存、离线快速缓存、限流计数 | 可重建，靠重连/TTL/回源恢复 |
| **对象存储(S3兼容)** | 附件二进制 | 消息里只存引用 |

原则：**Redis 和 RocketMQ 都不是权威，MySQL 才是**。Redis 缓存丢了不能导致消息永久丢失；离线副本是可丢缓存，能从 `im_message` 回源重建。

Redis 逻辑上拆两个池：**Presence**（在线状态/路由，有 TTL 和心跳续期）和 **Cache**（群成员等热点缓存，可重建）。两者淘汰策略、容量、故障影响不同，分开管理。

### 7.1 Presence V2 成员级 Hash（路由数据结构）

在线路由有两种并存的数据结构，由切换开关控制读写，迁移期可回滚：

| 角色 | Redis 数据 | 语义 |
|---|---|---|
| V1 旧路由 | `nightim:presence:<tenant>:<member>:<device>` | 单设备 Hash（`node_id` / `connection_id` / `expire_at`），整 Key TTL 120s。迁移期保留旧读写能力 |
| V2 新路由 | `nightim:presence:v2:<tenant>:<member>` | 每个租户成员一个 Hash。Field 为完整 `deviceId`，Value 为 UTF-8 JSON：`{"node_id":"...","connection_id":"...","expire_at":<Unix 毫秒>}` |
| 历史设备表 | `nightim:devices:<tenant>:<member>` | 原 ZSet（最近认证设备，默认最多 20 台、TTL 30 天），继续用于离线副本补建 |

要点：

- **设备逻辑过期 + 整 Key TTL 双保险**：单台设备是否在线只看 `expire_at > nowMs`（等于当前时间已失效）；整 Key 的 TTL（`ttl-ms`，默认 120000）负责清掉整个成员长期无活动的数据。不依赖 Redis 7.4 的 Hash 字段过期命令，兼容 6.2。
- **Lua 原子持有者语义**：Connect 的注册、续期、删除各有一段 Lua（`connect/src/main/resources/redis/presence_*.lua`），在同一次执行内读取旧值、校验 `connection_id` + `node_id` + 有效期、再写入；旧连接无法续期或删除新连接的路由。注册时只在有界范围内清理本成员 Hash 中过期/损坏 Field（物理上限默认 64，超限拒绝新设备并告警，不遍历异常大 Hash）。事件时间在入队时记录，滞留超过 TTL 的注册/心跳被判为 `stale_task` 拒绝执行。
- **V2 读取禁止 SCAN/KEYS/HSCAN**：Dispatch 按 `HGETALL` 读成员 Hash，批量查询用 `StringRedisTemplate.executePipelined` 对每个成员发一条 `HGETALL`（以及设备注册表 `ZREVRANGE`）；单成员上限 10 台先过滤过期/非法项，再按 `expire_at` 降序、`deviceId` 升序稳定截取，截断/损坏标记为 partial。失败成员、partial 成员不会伪造为离线。
- **V1 旧扫描隔离**：旧的 SCAN 实现只在 `LegacyPresenceScanner`，仅在读取模式 V1/SHADOW/CANARY 未命中租户时使用，由 `RepositoryGuardTest` 校验 V2 读取类中不出现 `.scan(` / `ScanOptions` / `.keys(` / `.hscan(`。

#### 配置开关（默认保持 V1，发布兼容代码不改变行为）

| 模块 | 配置项 | 环境变量 | 默认值 | 说明 |
|---|---|---|---|---|
| connect | `nightim.connect.presence.write-mode` | `NIGHT_IM_PRESENCE_WRITE_MODE` | `V1` | `V1` / `DUAL_V1`（双写，V1 权威）/ `DUAL_V2`（双写，V2 权威）/ `V2` |
| connect | `nightim.connect.presence.field-hard-limit` | `NIGHT_IM_PRESENCE_FIELD_HARD_LIMIT` | `64` | V2 成员 Hash 的 Field 物理保护上限 |
| connect | `nightim.connect.presence.ttl-ms` | `NIGHT_IM_CONNECT_PRESENCE_TTL_MS` | `120000` | 设备逻辑过期时长与整 Key TTL |
| dispatch | `nightim.dispatch.presence.read-mode` | `NIGHT_IM_PRESENCE_READ_MODE` | `V1` | `V1` / `V2` / `CANARY` / `SHADOW` |
| dispatch | `nightim.dispatch.presence.batch-enabled` | `NIGHT_IM_PRESENCE_BATCH_ENABLED` | `false` | V2 批量 HGETALL 与设备表批量 ZREVRANGE 开关 |
| dispatch | `nightim.dispatch.presence.batch-size` | `NIGHT_IM_PRESENCE_BATCH_SIZE` | `200` | 单批成员数（与 PushBatch 100 目标上限独立） |
| dispatch | `nightim.dispatch.presence.shadow-permille` | `NIGHT_IM_PRESENCE_SHADOW_PERMILLE` | `0` | SHADOW 对照采样千分比 |
| dispatch | `nightim.dispatch.presence.v2-tenant-ids` | — | `[]` | CANARY 模式启用 V2 的租户列表；空列表仍读 V1 |
| dispatch | `nightim.dispatch.presence.max-devices-per-member` | — | `10` | 投递上限（V1/V2 共用） |

#### 迁移与回滚顺序

1. 发布兼容代码：Connect `V1`、Dispatch `V1`，默认行为不变。
2. 预热：所有 Connect 切 `DUAL_V1`，等待至少两个 TTL；存量连接靠 PING 在续期 Lua 内补写 V2 Field，无心跳的连接需重新 AUTH。
3. 对照：Dispatch 切 `SHADOW`（从 `shadow-permille: 1` 开始），实际投递仍走 V1，按租户+成员稳定抽样读 V2 比较设备/节点/连接 ID。
4. 灰度：Dispatch 切 `CANARY` 并配置固定测试租户，先单查再开 `batch-enabled`。
5. 全读新路由：Dispatch 切 `V2`，保持 Connect `DUAL_V1` 预留回切。
6. 交接写入：所有 Connect 切 `DUAL_V2`（续期可重建缺失 V1），验证后完成回滚演练。
7. 退出兼容期：Connect `V2`、Dispatch `V2`，V1 自然过期后再独立清理旧扫描与迁移开关。

回滚：仅批量异常时先关 `batch-enabled`，保留 V2 精确单查；阶段 1–4 可直接把 Dispatch 读模式切回 `V1`（V1 仍有效）；阶段 5/6 后 V1 可能过期，先把 Connect 切回 `DUAL_V2` 经心跳重建 V1 并核对覆盖率，再回切读取。禁止清空 Redis 或全量删除 Presence 来“修复”切换。

**切换注意**：当前 topology 为 Redis 6.2 standalone，两个双写 Key 可放在同一段 Lua 的 `KEYS[1]/KEYS[2]`；若迁移到 Redis Cluster，V1 与 V2 Key 不保证同槽，**不能照搬跨 Key 双写脚本**，需改用按租户排空切换后重新 AUTH 的方案或另行评审。

#### 故障影响

- Presence 是路由缓存：Redis 不可用时 AUTH 仍放行，写任务只告警并计入 `results{result=error}`；Dispatch 读失败只影响本轮实时推送/撤回，离线与增量同步兜底。
- 单成员 V2 路由超过 `max-devices-per-member` 时截断并告警，`partial` 成员不会写离线副本（避免把在线设备误报为离线）。
- 路由写失败/双写不一致时通过 `mirror_failed` 与 SHADOW `diff` 指标暴露，不自动扩大重试。

#### 指标

Connect（Prometheus）：

- `nightim.connect.presence.queue.wait`（Timer）：写任务从提交到开始执行的等待耗时。
- `nightim.connect.presence.operation{op}`（Timer）：`register` / `renew` / `remove` 执行耗时。
- `nightim.connect.presence.results{op,result}`（Counter）：`result` 取值 `applied`、`backfilled`、`stale_task`、`at_capacity`、`missing`、`corrupt`、`owner_mismatch`、`expired`、`not_newer`、`wrong_type`、`mirror_failed`、`invalid_argument`、`error`、`queue_rejected`；`op=find` 时 `result` 为 `found`、`missing`、`expired`、`corrupt`。

Dispatch（Prometheus，标签仅有限枚举，不含设备/成员/消息 ID）：

- `nightim.dispatch.presence.route.lookups{op,path}`、`route.members`、`route.returned`、`route.expired`、`route.corrupt`、`route.truncated`、`route.partial_members`、`route.failed_members`、`route.failed`（Counter）；`route.duration{op,path}`（Timer）。`path` 为 `v1_scan` / `v2_single` / `v2_batch` / `shadow`。
- `nightim.dispatch.presence.device.lookups{op,path}`、`device.members`、`device.devices`、`device.failed_members`、`device.failed`（Counter）；`device.duration{op,path}`（Timer）。`path` 为 `single` / `batch`。
- `nightim.dispatch.presence.chunks{op,target,mode}`（Counter）与 `chunk_size{op,target}`（DistributionSummary）：`target` 为 `route` / `device`，`mode` 为 `single` / `batch`。
- `nightim.dispatch.presence.no_routes{op}`、`offline{op,result}`、`shadow{op,result}`（Counter，`result` 为 `saved`/`failed`，影子为 `sampled`/`match`/`diff`/`failed`）、`push_batch.duration{op}`（Timer）。`op` 为 `message`、`recall` 或 `unspecified`。

---

## 8. 工程规范与「判断性铁律」

项目有一套很强的工程纪律，通过两层来保证：

**第一层：自动化守卫测试**（`common/src/test/java/com/nightim/common/guard/` 下），用 ArchUnit 在字节码层强制校验：禁止字段注入（统一构造器注入）、禁止直接写标准输出（统一 SLF4J）、禁止 `@Transactional` 用错位置、禁止裸线程池和无界队列、唯一键约束、已读表形状、禁止 `System.out`、模块依赖方向、yaml 明文密钥、日志字符串拼接等。这些是「抓得住的」，CI 会跑。

**第二层：判断性铁律**（根 `AGENTS.md` 里明确「自动化抓不到，必须遵守」），这才是最需要记的，共 12 条，最核心的几条是：

1. `tenant_id` 只能来自认证上下文。
2. 一次发送从 `client_msg_id` 到成功，所有重试复用同一个 UUID。
3. `seq` 会话内单调递增、允许跳号，不得假设连续。
4. 四种 ACK 语义不得混用。
5. `im_message` 只存一份正文，群副本不入库。
6. 已读是每消息一行 `read_members` JSON；`last_read_seq` 只做未读水位。
7. 同步游标按 `device_id + conversation_id` 客户端持有。
8. 数据库事务内不得发起网络调用；MQ 发布在提交后、事务外。
9. Message 决定「发给谁」，Dispatch 决定「怎么送达」。
10. EventLoop 上禁止阻塞；Presence 按 `connection_id` 条件操作。
11. 实体不直接作 Controller 返回值；日志不打印正文/手机号/token。
12. 新增方法写中文 Javadoc 说明用途与边界。

---

## 9. 当前状态：哪些是定案、哪些还是坑

设计文档里大量内容标了「建议/待确认/候选」，代码也不是全部落地。作为要开始动手的人，你需要知道**哪些是已经实现的、哪些还是纸面设计或已知缺口**：

**已定案并有代码**：WebSocket Protobuf 协议（ADR-020）、首帧 AUTH 鉴权（ADR-021）、登录与 JWT（ADR-018）、群消息副本不入库模型（ADR-014）、方案 C 消息可靠性（ADR-009）、已读回执 V9 结构（每消息一行 JSON 数组）。

**明确的已知缺口 / 未验证项**（各模块 AGENTS.md 的「已知限制」都写了，动手前建议读一遍）：
- 部分迁移脚本（V7 撤回、V8 已读水位、V9 已读回执）**尚未在开发 MySQL 执行**，真实 MySQL 用例没跑过。
- 已读回执的 MQ 消费端是「入 buffer 即 ACK」，不是 flush 成功才 ACK，进程崩溃可能丢未落库事件（与规格的已知差异）。
- 精确已读能给出「已读成员名单」，但**未读名单不可得**（接收快照没落库）。
- ES 搜索是单节点、单 shard、无副本，没做附件内容抽取和 IK 分词。
- Connect 启动时从文件加载公钥，没消费 Gateway 的 JWKS，密钥轮换要重启。
- logout/禁用成员不会主动踢掉已建立的 WebSocket，有最长 30 分钟 token 有效窗口。

**纸面设计、明确「未定案不要自己实现」**（根 AGENTS.md 专列了）：Redis 预占发号、Outbox/RocketMQ 事务消息、会话级变更事件表/`event_seq`、群成员版本号/`join_seq`/`leave_seq`、消息表分区/分库分表、Spring Cloud 全家桶。这些是刻意「不做」的，别在没批准的情况下自己往上加。

---

## 10. 建议的阅读路径

按这个顺序读代码，能最快建立完整心智模型：

1. **`message` 模块的 `MessageSendService` → `MessagePersistenceService` → `MessageRecipientExpansionService`**：发送链路、幂等、seq、群成员展开、副本不入库，全在这三处。这是系统的「心脏」。
2. **`dispatch` 模块的 `PushDispatcher`**：看「怎么送达」——去重、Presence 路由、按节点聚合、离线兜底。
3. **`connect` 模块的 `WsFrameHandler`**：看首帧鉴权、心跳、EventLoop 上的非阻塞处理、背压。
4. **`common/src/main/proto/im/ws/v1/ws_protocol.proto`**：客户端协议的权威定义，和 `docs/api/websocket-protocol.md` 对齐。
5. **各模块的 `AGENTS.md`**：比本文更细的职责、约束、验收和已知限制，改哪个模块就读哪个。

最后重申一遍：**设计文档是唯一权威，代码是它的落地**。读到设计文档和代码不一致的地方，先停下，报告，不要自己动手改代码去「修正」。
