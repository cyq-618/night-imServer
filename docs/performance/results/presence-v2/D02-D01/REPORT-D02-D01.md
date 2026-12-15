# D02-D01 性能瓶颈源码排查与可观测性改造报告

> 日期：2026-12-15（UTC+8）
> 范围：NightIM Presence V2 Hash + Pipeline 版本（1000 人群 / 9 台在线接收设备 / 6 QPS 通过、7 QPS 接收 P99 3874ms、ACK P99 1744ms）。
> 约束遵守：**未增加 MQ 消费线程（默认仍 4/16）、未改 Pipeline 分片大小、未关闭离线消息、未增加本地缓存、未改 Redis 数据结构、未引入 Outbox 等业务架构改造**。仅新增源码排查、观测指标、抽样日志、配置开关与可选独立线程配置项（默认行为不变）。

---

## 0. 结论速览

| 任务 | 状态 | 要点 |
|---|---|---|
| 一、MQ 积压指标 NaN 修复 | 已修复并验证 | Micrometer `Gauge.builder(name, state, fn)` 只弱引用 `state`。旧 `MqBacklogMetrics` 把临时 `LongSupplier` lambda（`consumer::localBacklog`）当 state，GC 回收后 Gauge 变 `NaN`。改为 `MqBacklogMetrics` 强引用 Supplier、以 `this` 作 Gauge state；不可用返回 `-1` 并新增 `local_backlog_available`（1/0），与真实 0 积压区分 |
| 二、Message 链路耗时 | 已补充 | 新增 DB 连接获取、SELECT FOR UPDATE、正文写入、已读水位、事务提交、异步排队、成员展开、MQ 发布阶段耗时；新增 MQ 发布成功/失败/超时/熔断/跳过计数与异步线程池拒绝计数 |
| 三、Dispatch 链路耗时 | 已补充 | 新增消费回调并发 Gauge、回调耗时、批次事件数、分片处理耗时、V2 解析耗时、在线/历史/离线设备数量分布、离线写耗时、gRPC 推送目标结果计数 |
| 四、Connect 链路耗时 | 已补充 | 新增接收至转发、Message gRPC 调用、ACK 等待（写队列等待）、PushBatch 请求处理、WebSocket 写队列等待与写出耗时 |
| 五、专项源码检查 | 已完成 | 8 项逐条给出代码位置与结论；普通消息消费者新增**可选**独立线程配置，默认仍 4/16 |
| 监控设计 | 已实现 | 所有新增/相关 Timer 开启直方图（`publishPercentileHistogram`）；可选单消息/单分片抽样日志（默认关闭）；只允许枚举标签；无正文/Token；可整体关闭新指标回退 |

---

## 1. 任务一：MQ 积压指标 `NaN` 修复

### 1.1 根因

```java
// 旧实现（dispatch/metrics/MqBacklogMetrics.java）
Gauge.builder("nightim.dispatch.mq.local_backlog", backlogSupplier, supplier -> supplier.getAsLong())
    .register(registry);
```

- `DispatchMqConfiguration.mqBacklogMetrics(...)` 传 `consumer::localBacklog` 临时方法引用 lambda，Spring 只强引用 `MqBacklogMetrics` Bean，不引用这个 lambda。
- Micrometer Gauge 对 state 只持 `WeakReference`，JMX/GC 后 state 被回收，Gauge 读数为 `Double.NaN`，Prometheus 表现为 `NaN`；`supplier -> supplier.getAsLong()` 也无任何不存在的 state 保护。
- `MessageCreatedMqConsumer.localBacklog()` 本身在消费者未启动、异常时返回 `-1`，但因 Gauge state 被回收，这个 `-1` 永远读不到。

### 1.2 修复（`dispatch/src/main/java/com/nightim/dispatch/metrics/MqBacklogMetrics.java`）

- `MqBacklogMetrics` 用 `private final LongSupplier backlogSupplier` **强引用** Supplier；
- 注册 Gauge 时以 `this` 作为 state（Spring 单例 Bean 强引用，不会被 GC）：
  - `nightim.dispatch.mq.local_backlog`：返回 `supplier.getAsLong()`，`<0` 或异常统一返回 `-1`；
  - 新增 `nightim.dispatch.mq.local_backlog_available`：可用返回 `1`，不可用返回 `0`。
- 语义保持：消费者未启动/读取异常 = `-1`（且 available=0），真实无积压 = `0`（且 available=1）。

### 1.3 验证

- 单测 `dispatch/src/test/java/com/nightim/dispatch/metrics/MqBacklogMetricsTest.java`：5 项全部通过：
  - 正常值暴露；0 与变化值（0→42→0）反映；Supplier 抛异常返回 `-1` 且不抛异常；消费者未启动 `-1`；**GC 后仍有效**（创建临时 lambda 后连续 `System.gc()`/`runFinalization()`，读数仍为 11 并随 AtomicLong 变 23，不再 NaN）。
- 本地真实栈冒烟（见 §8）：`nightim_dispatch_mq_local_backlog{application="night-im-dispatch"} 0.0`、`nightim_dispatch_mq_local_backlog_available{...} 1.0`（非 NaN）。

---

## 2. 任务二：Message 链路耗时与发布计数

新增 `message/src/main/java/com/nightim/message/metrics/MessagePerfMetrics.java` 与 `MessageMetricsConfiguration.java`，注入 `MessageSendService`、`MessagePersistenceService`、`MessageRecipientExpansionService`、`RocketMqMessageEventPublisher`（构造器均为唯一构造器，相关单测已同步更新）。

| 要求 | 实现位置 | 指标 |
|---|---|---|
| 1. 获取数据库连接耗时 | `message/config/TimedHikariDataSource.java`（继承 `HikariDataSource` 重写 `getConnection`）+ `DataSourceConfiguration.messageDataSource` 装配（`ObjectProvider<MeterRegistry>`，无注册表时不装计时器） | `nightim.message.db.connection.acquire`（Timer，语义为应用侧从 Hikari 池获取连接耗时，不改变连接对象与事务语义） |
| 2. SELECT FOR UPDATE 耗时 | `MessagePersistenceService.persist` 包裹 `selectActiveForUpdate` | `nightim.message.send.stage{stage="select_for_update"}` |
| 3. 消息正文写入耗时 | `persist` 包裹 `buildPayload + serialize + insert` | `nightim.message.send.stage{stage="message_insert"}` |
| 4. 已读水位更新耗时 | `persist` 包裹 `readCursorService.advance` | `nightim.message.send.stage{stage="read_cursor_update"}` |
| 5. 数据库事务提交耗时 | `persist` 注册 `TransactionSynchronization`：`beforeCommit` 起算，`afterCommit` 记账；`afterCompletion` 区分 committed/rolled_back | `nightim.message.send.stage{stage="tx_commit"}` + `nightim.message.tx.result{result}` |
| 6. 异步任务排队耗时 | `MessageSendService.publishAfterCommit` 提交前记纳秒，任务开始处记录差值 | `nightim.message.send.stage{stage="async_queue_wait"}` |
| 7. 群成员展开耗时 | `MessageRecipientExpansionService.publishCopies` 包裹 `groupMemberCache.getMemberIds` / `selectRecipientMemberIds` | `nightim.message.send.stage{stage="member_expansion"}` |
| 8. MQ 发布耗时 | `publishCopies` 每个分片 `publisher.publish(event)` 前后计时（按分片记账） | `nightim.message.send.stage{stage="mq_publish"}` |
| 9. 发布失败/超时/熔断/跳过/线程池拒绝 | `RocketMqMessageEventPublisher.send/ensureProducer/markUnavailable`（成功/失败/超时/启动失败熔断/冷却跳过）；`MessageSendService.publishAfterCommit` 捕获 `RejectedExecutionException`；`MessageRecipientExpansionService` MQ 关闭时跳过 | `nightim.message.mq.publish{result="success\|failure\|timeout\|circuit_open\|skipped"}` + `nightim.message.async.rejected` |

说明：

- 超时判定：异常类名或 message 含 `timeout` 归 `timeout`，其余发送异常归 `failure`；发送返回非 `SEND_OK` 也计 `failure`（不改变原有不回滚/熔断行为）。
- MQ 关闭（`nightim.message.mq.enabled=false`）时 `publishCopies` 计 `skipped` 后直接返回，行为不变。
- 原 `SendMetrics` 外部契约不变，补充 `publishPercentileHistogram()` 使 `nightim.message.send.duration` 支持分位数直方图。

---

## 3. 任务三：Dispatch 链路耗时

新增 `dispatch/src/main/java/com/nightim/dispatch/metrics/DispatchPerfMetrics.java`；扩展 `PresenceReadMetrics`（解析耗时 + 全部 Timer 直方图）。

| 要求 | 实现位置 | 指标 |
|---|---|---|
| 1. 消费回调实际并发数量 | `DispatchPerfMetrics`（AtomicInteger + Gauge，`this` 强引用 state）；`MessageCreatedConsumer`/`MessageRecalledConsumer` 回调入口/出口 `callbackStart/End` | `nightim.dispatch.mq.callback.active{consumer="message\|recall"}` |
| 2. 消费回调开始与完成时间 | 消费者回调记录 `startMs/endMs/durationMs` 抽样日志（`phase=consume_start`/`consume_end`）；回调耗时 Timer | 日志 `PERF_TRACE ... startMs= endMs= durationMs=`；`nightim.dispatch.mq.consume.callback.duration{consumer}` |
| 3. 每个消费批次事件数量 | `callbackEnd` 记录有效事件数 | `nightim.dispatch.mq.consume.batch.events{consumer}`（DistributionSummary） + `nightim.dispatch.mq.consume.events{consumer}`（Counter） |
| 4. 每个分片处理总耗时 | `PushDispatcher.dispatchEvent` / `RecallPushDispatcher.dispatch` 事件级计时 | `nightim.dispatch.shard.duration{op="message\|recall"}` |
| 5. Presence 批量查询耗时 | 既有 `RedisPresenceRouteLocator` + `PresenceReadMetrics`；Timer 补直方图 | `nightim.dispatch.presence.route.duration{op,path="v2_batch"}` |
| 6. 历史设备批量查询耗时 | 既有 `RedisDeviceRegistryReader`；Timer 补直方图 | `nightim.dispatch.presence.device.duration{op,path="batch"}` |
| 7. Redis 结果转换及解析耗时 | `RedisPresenceRouteLocator.readV2Single/readV2Batch` 包裹 `toFields + PresenceHashParser.parse`（含 JSON 解码、排序、截断） | `nightim.dispatch.presence.parse.duration{op,path="v2_single\|v2_batch"}` |
| 8. 在线设备数量 | `dispatchEvent` 累计 `onlineDevices`（返回路由数） | `nightim.dispatch.shard.online.devices{op}`（DistributionSummary） + 既有 `nightim.dispatch.presence.route.returned` |
| 9. 历史设备数量 | `dispatchEvent` 累计注册表设备数 | `nightim.dispatch.shard.registry.devices{op="message"}` |
| 10. 每片离线设备数量 | `dispatchEvent` 累计本事件离线写次数（saved+failed 增量） | `nightim.dispatch.shard.offline.devices{op="message"}` |
| 11. 离线写入次数及累计耗时 | `append` 包裹 `offlineWriter.write`；既有 offline 计数保留 | `nightim.dispatch.offline.write.duration`（Timer） + `nightim.dispatch.presence.offline{op,result}` / `nightim.dispatch.offline{result}` |
| 12. gRPC 推送耗时 | 既有 `pushBatch` 计时补直方图 | `nightim.dispatch.presence.push_batch.duration{op="message\|recall"}` |
| 13. 推送成功与失败次数 | `PushDispatcher.countResults/pushNode` 与 `RecallPushDispatcher.countResults/pushNode` | `nightim.dispatch.grpc.push.targets{op,status="delivered\|not_connected\|misrouted\|failed"}`（既有 `nightim.dispatch.push.results{status}` 等保留） |

`nightim.dispatch.presence.route.duration` / `device.duration` / `push_batch.duration` / `parse.duration` 均使用 `publishPercentileHistogram()`（最小 1ms、最大 30s）。

---

## 4. 任务四：Connect 链路耗时

新增 `connect/src/main/java/com/nightim/connect/metrics/ConnectPerfMetrics.java`、`WsWriteTrace.java`、`WsWriteTraceHandler.java`；装配于 `ConnectConfiguration`、`NettyWsServer`、`WsFrameHandler`、`ConnectPushService`。

| 要求 | 实现位置 | 指标 / 日志 |
|---|---|---|
| 1. 接收客户端消息至转发 Message 的耗时 | `WsFrameHandler.channelRead0` 入口记录纳秒，`handleSendMessage` 调 `messageSender.send` 前记账（含帧解析、校验、限流） | `nightim.connect.frame.received_to_forward` |
| 2. Message gRPC 调用耗时 | `handleSendMessage` 调用前记录 `grpcStart`，`FutureCallback.onSuccess/onFailure` 记录；同步构造异常记 error | `nightim.connect.message.grpc.duration{result="ok\|error"}` |
| 3. ACK 写入等待耗时 | ACK 写帧标记 `kind=ack` + 入队时间，`WsWriteTraceHandler` 在 EventLoop 实际写出时记录等待 | `nightim.connect.ws.write.wait{kind="ack"}` |
| 4. 接收 Dispatch 推送请求耗时 | `ConnectPushService.pushBatch` 起止计时 | `nightim.connect.push.request.duration{misrouted="true\|false"}` |
| 5. WebSocket 写队列等待及写出耗时 | `WsWriteTrace.mark(channel, kind)` + `WsWriteTraceHandler`（放在 `IdleStateHandler` 之后、`WsFrameHandler` 之前；`ConnectPushService` 直接 `channel.writeAndFlush` 也会经过）；写完成监听 promise | `nightim.connect.ws.write.wait{kind}`、`nightim.connect.ws.write.out{kind,result="ok\|fail"}`；`kind` 为 ack/push/pong/auth/error/kick/client_ack/read_receipt_ack/other |

所有新增 Timer 均开启直方图（`ws.write.*` / `received_to_forward` 最小 100µs，gRPC/push 最小 1ms，最大 30s）。

---

## 5. 任务五：专项源码检查

| # | 问题 | 代码位置 | 结论 |
|---|---|---|---|
| 1 | V2 是否仅对在线路由与历史设备读取实现了 Pipeline 批量优化？ | `dispatch/.../presence/RedisPresenceRouteLocator.java:166`（`readV2Batch`，`executePipelined` 逐成员 `HGETALL`）；`dispatch/.../device/RedisDeviceRegistryReader.java:74`（`findDevicesBatch`，`executePipelined` 逐成员 `ZREVRANGE`）；单查路径 `findRoutes` HGETALL / `findDevices` ZREVRANGE | **是**。批量只覆盖 V2 在线路由（HGETALL）和历史设备注册表（ZREVRANGE）；V1 legacy 扫描只在 `LegacyPresenceScanner`，V2 路径无 SCAN/KEYS/HSCAN。`batchEnabled=false` 时为逐成员单查，仍无 SCAN。 |
| 2 | 离线消息写入是否仍逐设备同步执行？ | `PushDispatcher.append:495` → `DefaultOfflineMessageWriter.write:38` → `RedisOfflineMessageStore` `redis.execute(...)`（Lua，`:65/:85`） | **是**。每个离线设备一台一次同步 Lua 调用，无 Pipeline/批量、无异步队列（与 Presence 写有独立有界队列不同）。 |
| 3 | 离线消息写入是否发生在在线 gRPC 推送之前？ | `PushDispatcher.dispatch:185/189`（先 `dispatchEvent` 全部事件，后 `pushNode`）；`dispatchEvent` 内逐成员 `saveOfflineForAbsentDevices` → `append` | **是**。当前实现会先完成所有事件的在线路由/注册表查询及「历史设备−在线设备」离线写，再统一按节点 gRPC 推送；推送失败/NOT_CONNECTED 产生的离线写则在 `pushNode` 内进行。 |
| 4 | 离线设备是否可能阻塞在线设备消息投递？ | 同上：`append` 在 `dispatchEvent` 的消费回调线程同步执行；RocketMQ 消费回调线程与 gRPC 推送共用同一事件循环；35 次离线写/消息在当前数据分布下全部串行在推送前 | **是**。离线设备数量（历史设备−在线设备）越多，在线推送被延后越多；离线 Redis 慢/GC 会直接拖慢同一消费线程上的在线推送。事件级指标 `shard.offline.devices`、`offline.write.duration`、`shard.duration` 可量化该影响。 |
| 5 | 是否重复序列化相同消息正文？ | ① `MessagePersistenceService.serialize`（`:101/191`）序列化 `payload_json` 一次；② `RocketMqMessageEventPublisher.send`（`:58`）对每个分片事件整包 `writeValueAsString(event)`（1000 人群 5 片 → 正文随事件重复序列化 5 次）；③ `ConnectPushService.envelope/push`（`:102/:116`）每个推送目标重新构造 `WsEnvelope` 并 `toByteArray()`（同消息 9 台设备 → 序列化 9 次）；④ `RedisOfflineMessageStore` 每离线设备一次 `OfflineMessage` JSON 序列化（`offlineJson`/Lua 参数） | **存在多处重复序列化**：事务外 MQ 按分片重复、Connect 按目标设备重复、离线副本按设备重复；`PushDispatcher` 内同一事件复用同一 `PushMessage`（未按目标重复构造）。本轮按约束不做业务结构改造，仅给出指标/解析耗时定位。 |
| 6 | RocketMQ 消费线程配置 4/16，实际如何决定消费者并发数量？ | `DispatchProperties.Mq.consumeThreadMin=4/consumeThreadMax=16`（规范化 `DispatchProperties.java`）；`MessageCreatedMqConsumer.startConsumer:63-64` 调 `DefaultMQPushConsumer.setConsumeThreadMin/Max`；`MessageRecalledMqConsumer:63-64` 同样设置 | `DefaultMQPushConsumer` 用 min/max 创建 `ConsumeMessageConcurrentlyService` 的线程池（core=min，max=max，队列无界需由 Broker/拉取流控限制）；**实际并发回调数 = min(线程池可分配线程数, 分配给本实例的 MessageQueue 并发处理数)**。当前 topic 4 个队列、单消费者实例，实际并发上限受 4 个队列约束（本次新增 `nightim.dispatch.mq.callback.active` 可直接观测真实并发；`4/16` 仅允许最多 16 线程，不能突破队列数）。 |
| 7 | 普通消息与撤回是否共享消费线程配置？ | `MessageCreatedMqConsumer:63-64`（改后读 `effectiveMessageConsumeThreadMin/Max`，默认取自共享 `consumeThreadMin/Max`）；`MessageRecalledMqConsumer:63-64`（直接读共享 `consumeThreadMin/Max`）；两消费者共用 `DispatchProperties.Mq` | **是**。默认两者共用 `nightim.dispatch.mq.consume-thread-min=4 / consume-thread-max=16`。 |
| 8 | 普通消息消费者能否独立配置线程数？默认行为？ | 新增 `DispatchProperties.Mq.messageConsumeThreadMin/Max`（`DispatchProperties.java`），`effectiveMessageConsumeThreadMin/Max()`：`<=0` 沿用共享 `consumeThreadMin/Max`，最大值不小于最小值；`MessageCreatedMqConsumer` 使用 effective 值；`application.yml` 增加 `message-consume-thread-min/max` 环境变量占位（默认 0） | **已提供可选独立配置**：`nightim.dispatch.mq.message-consume-thread-min/max`（`NIGHT_IM_DISPATCH_MESSAGE_CONSUME_THREAD_MIN/MAX`）；默认 0 → 4/16 与改造前完全一致，撤回消费者继续用共享配置；单测 `DispatchMqThreadsTest` 覆盖默认继承、独立覆盖、部分覆盖与 clamp。 |

---

## 6. 监控设计、开关与回退

### 6.1 直方图与 P50/P95/P99

- 所有新增/改造耗时 Timer（`nightim.message.send.stage`、`nightim.message.db.connection.acquire`、`nightim.message.send.duration`、`nightim.dispatch.mq.consume.callback.duration`、`nightim.dispatch.shard.duration`、`nightim.dispatch.offline.write.duration`、`nightim.dispatch.presence.route.duration` / `device.duration` / `parse.duration` / `push_batch.duration`、`nightim.connect.frame.received_to_forward`、`nightim.connect.message.grpc.duration`、`nightim.connect.ws.write.wait`、`nightim.connect.ws.write.out`、`nightim.connect.push.request.duration`）均调用 `publishPercentileHistogram()`，实现中设置合理的最小/最大期望值（100µs/1ms ～ 30s），Prometheus 导出 `*_bucket` 供 `histogram_quantile(0.5/0.95/0.99, sum by (le, ...)(rate(..._bucket[1m])))` 计算；未伪造任何性能数字。
- 不把租户、成员、设备、消息、分片 ID 作为 Prometheus 标签；标签仅 `op/consumer/path/stage/result/status/kind/misrouted` 等有限枚举。

### 6.2 单消息 / 单分片抽样追踪

- 公共抽样器：`common/src/main/java/com/nightim/common/metrics/PerfTrace.java`（确定性哈希，`samplePermille=0` 默认关闭，`1000` 全量；同一 key 结果稳定）。
- 日志均为 `PERF_TRACE` 前缀、SLF4J 占位符输出；只含 `messageId/seq/copyId` 与耗时/数量字段，**不记录消息正文、Token、明文凭据**，不动态创建指标标签：
  - Message：`phase=persist`（selectLockMs/insertMs/cursorMs）、`phase=send`（totalMs）、`phase=shard`（shardIndex/totalShards/recipients/expandMs/publishMs）；
  - Dispatch：`consume_start`/`consume_end`（startMs/endMs/durationMs/received/events）、`phase=shard op=message`（members/onlineDevices/registryDevices/offlineWrites/routeMs/deviceMs/offlineMs/shardMs）、`phase=shard op=recall`；
  - Connect：`phase=push`（deviceId/status，按目标设备，仅字段定位）。
- 抽样键：Message 消息级 `message:{messageId}:{seq}` 与持久化 `persist:{clientMsgId}`；分片级 `copyId`（MQ key 写入 copyId/eventId）；Connect 推送按 `copyId`（`PushMessage.copyId`）。
- 开销控制：默认 `trace-sample-permille=0` 不产生日志；采样只做一次哈希判断，不缓存、不额外序列化；指标开关关闭时只做布尔判断。

### 6.3 开关与默认值（三个模块统一）

| 模块 | 配置（yml） | 环境变量 | 默认 | 作用 |
|---|---|---|---|---|
| message | `nightim.observability.metrics-enabled` | `NIGHT_IM_OBSERVABILITY_METRICS_ENABLED` | `true` | `false` 时不注册/不记录 D02 新增细粒度指标（`MessagePerfMetrics`），保留 `SendMetrics`、`hikaricp`/JVM/Actuator 既有指标 |
| dispatch | `nightim.observability.metrics-enabled` | 同上 | `true` | `false` 时 `DispatchPerfMetrics`/`PresenceReadMetrics` 新指标为空操作；原有 `DispatchMetrics`/`PushBatchMetrics`/`MqBacklogMetrics` 保留（积压修复不依赖开关） |
| connect | `nightim.observability.metrics-enabled` | 同上 | `true` | `false` 时 `ConnectPerfMetrics` 为空操作；原有 `ConnectMetrics` 保留 |
| 全部 | `nightim.observability.trace-sample-permille` | `NIGHT_IM_OBSERVABILITY_TRACE_SAMPLE_PERMILLE` | `0` | 抽样日志千分比；建议排障时 `1`（千分之一）或定向压测设置 `1000`，排障后回退 0 |
| dispatch（可选） | `nightim.dispatch.mq.message-consume-thread-min/max` | `NIGHT_IM_DISPATCH_MESSAGE_CONSUME_THREAD_MIN/MAX` | `0`（继承 `consume-thread-min/max=4/16`） | 仅普通消息消费者独立线程，默认行为不变；本阶段未修改默认值 |

### 6.4 回退方案

1. **仅关新指标（推荐首选）**：各服务设置 `NIGHT_IM_OBSERVABILITY_METRICS_ENABLED=false` 重启（或按滚动方式），新增 Timer/Counter/Gauge 停止记录，业务行为与既有指标不变。
2. **仅关追踪日志**：`NIGHT_IM_OBSERVABILITY_TRACE_SAMPLE_PERMILLE=0`（已默认），无重启脚本依赖时可滚动重启生效。
3. **代码/镜像回滚**：回滚到上一版镜像/ jar；本轮未改表结构、Redis Key 结构、MQ Topic/协议、默认消费线程，回滚无数据迁移成本。
4. **指标基数异常处理**：若监控侧发现标签/基数异常，先关 `metrics-enabled`，仅关闭新指标不影响链路；`MqBacklogMetrics` 修复与 `local_backlog_available` 可独立保留。

---

## 7. 完整指标名称与含义

### 7.1 Message（Micrometer 名称，Prometheus 通常转 `_total`/`_seconds`）

| 指标 | 类型 | 标签 | 含义 |
|---|---|---|---|
| `nightim.message.send.stage` | Timer（histogram） | `stage=select_for_update\|message_insert\|read_cursor_update\|tx_commit\|async_queue_wait\|member_expansion\|mq_publish`（枚举中 `send_total` 保留未埋点） | 发送链路各阶段耗时；`mq_publish` 按分片事件记录 |
| `nightim.message.db.connection.acquire` | Timer（histogram） | 无 | 应用侧从 Hikari 池获取连接耗时（`TimedHikariDataSource.getConnection`） |
| `nightim.message.send.duration`（既有增强） | Timer（histogram） | 无 | gRPC SendMessage 服务端总耗时（既有指标，补直方图桶） |
| `nightim.message.mq.publish` | Counter | `result=success\|failure\|timeout\|circuit_open\|skipped` | MQ 发布结果：成功、非超时失败、超时、进入熔断/冷却、跳过（producer 不可用或 MQ 关闭） |
| `nightim.message.async.rejected` | Counter | 无 | 提交后异步发布任务被 `message-event` 线程池拒绝次数 |
| `nightim.message.tx.result` | Counter | `result=committed\|rolled_back` | 消息事务提交结果次数 |

### 7.2 Dispatch

| 指标 | 类型 | 标签 | 含义 |
|---|---|---|---|
| `nightim.dispatch.mq.local_backlog` | Gauge | 无 | 本地待消费消息数（修复后 GC 稳定；`-1` 不可用） |
| `nightim.dispatch.mq.local_backlog_available` | Gauge | 无 | 积压指标可用性（1 可用 / 0 不可用） |
| `nightim.dispatch.mq.callback.active` | Gauge | `consumer=message\|recall` | 当前正在执行的 MQ 消费回调并发数 |
| `nightim.dispatch.mq.consume.callback.duration` | Timer（histogram） | `consumer` | 单次消费回调耗时 |
| `nightim.dispatch.mq.consume.events` | Counter | `consumer` | 回调处理的有效事件总数 |
| `nightim.dispatch.mq.consume.batch.events` | DistributionSummary | `consumer` | 每个回调批次的有效事件数分布 |
| `nightim.dispatch.shard.duration` | Timer（histogram） | `op=message\|recall` | 单个分片事件处理耗时（不包含事件后聚合的节点 gRPC 推送） |
| `nightim.dispatch.shard.online.devices` | DistributionSummary | `op` | 单分片返回/生成的在线设备数 |
| `nightim.dispatch.shard.registry.devices` | DistributionSummary | `op=message` | 单分片从历史设备注册表读取的设备数 |
| `nightim.dispatch.shard.offline.devices` | DistributionSummary | `op=message` | 单分片离线副本写入次数（saved+failed） |
| `nightim.dispatch.offline.write.duration` | Timer（histogram） | 无 | 单次离线副本写入耗时 |
| `nightim.dispatch.grpc.push.targets` | Counter | `op=message\|recall`, `status=delivered\|not_connected\|misrouted\|failed` | gRPC 推送目标结果计数 |
| `nightim.dispatch.presence.route.duration` | Timer（histogram） | `op`,`path=v1_scan\|v2_single\|v2_batch\|shadow` | Presence 路由读取耗时（V2 批量 = `v2_batch`） |
| `nightim.dispatch.presence.route.parse`（实际名 `nightim.dispatch.presence.parse.duration`） | Timer（histogram） | `op`,`path` | V2 Hash 转换、JSON 解析、排序、截断耗时 |
| `nightim.dispatch.presence.device.duration` | Timer（histogram） | `op`,`path=single\|batch` | 历史设备注册表查询耗时（批量 ZREVRANGE = `batch`） |
| `nightim.dispatch.presence.push_batch.duration` | Timer（histogram） | `op=message\|recall` | gRPC PushBatch 调用耗时 |
| `nightim.dispatch.presence.chunks` / `chunk_size`（既有） | Counter / DistributionSummary | `op,target,mode` | 路由/设备查询分块次数与成员数分布 |
| `nightim.dispatch.presence.offline`（既有） | Counter | `op,result=saved\|failed` | 离线写入结果计数（与既有 `nightim.dispatch.offline{result}` 并存） |
| `nightim.dispatch.presence.route.lookups/returned/expired/corrupt/truncated/partial_members/failed_members`（既有） | Counter | `op,path` | 路由查询批次、返回设备、过期/损坏/截断/部分/失败成员计数 |
| `nightim.dispatch.push.results{status}` / `nightim.dispatch.offline{result}`（既有） | Counter | — | 既有普通消息投递汇总（保留不变） |

### 7.3 Connect

| 指标 | 类型 | 标签 | 含义 |
|---|---|---|---|
| `nightim.connect.frame.received_to_forward` | Timer（histogram） | 无 | 客户端帧进入帧处理器到开始调用转发 Message 的耗时 |
| `nightim.connect.message.grpc.duration` | Timer（histogram） | `result=ok\|error` | Connect → Message gRPC 异步调用耗时（成功/失败含超时） |
| `nightim.connect.ws.write.wait` | Timer（histogram） | `kind=ack\|push\|pong\|auth\|error\|kick\|client_ack\|read_receipt_ack\|other` | WebSocket 写请求入队到 EventLoop 实际执行写出的等待耗时（`kind=ack` 即 ACK 写入等待） |
| `nightim.connect.ws.write.out` | Timer（histogram） | `kind`, `result=ok\|fail` | WebSocket 写出到写 promise 完成/失败耗时 |
| `nightim.connect.push.request.duration` | Timer（histogram） | `misrouted=true\|false` | 接收并完整处理一次 Dispatch PushBatch 请求耗时 |
| `nightim.connect.connections` / `auth` / `push.*` / `read_receipt.publish_failed`（既有） | Counter/Gauge | 既有 | 既有连接/认证/推送计数保留不变 |

### 7.4 抽样日志字段（`PERF_TRACE`，默认关闭）

- Message：`svc=message phase=persist|send|shard messageId= seq= copyId= selectLockMs=/insertMs=/cursorMs=/totalMs=/shardIndex=/totalShards=/recipients=/expandMs=/publishMs=`
- Dispatch：`svc=dispatch phase=consume_start|consume_end|shard consumer=message|recall op=message|recall copyId= messageId= seq= startMs= endMs= durationMs= received= events= members= onlineDevices= registryDevices= offlineWrites= routeMs= deviceMs= offlineMs= shardMs=`
- Connect：`svc=connect phase=push messageId= seq= copyId= deviceId= status=`
- 所有字段仅用于日志关联（grep 按 `messageId`/`seq`/`copyId`），不进入 Prometheus 标签，不含正文与 Token。

---

## 8. 编译、单元测试与本地冒烟结果

### 8.1 构建与单元测试（本机真实执行）

- `.\build.ps1`（全模块 `-DskipTests package`）：**BUILD SUCCESS**（message/dispatch/connect/common/gateway 全部打包含本轮改动）。
- `.\mvnw.cmd test`：**BUILD SUCCESS**，全部模块测试通过（Failures/Errors=0）：
  - common 81、gateway 71、message 194、dispatch 79、connect 58（最终全量输出，全部 0 失败；新增/扩展用例：`PerfTraceTest` 4、`MessagePerfMetricsTest` 3、`MessageInstrumentationTest` 3、`DispatchPerfMetricsTest` 3、`DispatchMqThreadsTest` 3、`DispatchConsumerInstrumentationTest` 2、`MqBacklogMetricsTest` 5（含 GC/不可用/0积压/变化）、`ConnectPerfMetricsTest` 3、`WsWriteTraceHandlerTest` 2，既有 68/53 等用例回归通过）。
- `.\mvnw.cmd spotless:check`：**BUILD SUCCESS**。

### 8.2 本地真实 Redis + MySQL + RocketMQ 冒烟（功能验证，非性能结论）

- 方式：用本轮 `build.ps1` 产出的 jar 本机启动 gateway/message/dispatch/connect（8081/8084/8085/9001/9002/9090/9101/9102），连接 VM5 `192.168.10.105` 的 MySQL/Redis/RocketMQ；使用独立测试 topic/消费组 `*-d02` 与 `NIGHT_IM_OBSERVABILITY_TRACE_SAMPLE_PERMILLE=1000`（仅冒烟收集日志），MQ 发布正常；复用 `WsFunctionalTest` 本地副本（登录→AUTH→单聊 3 条→群聊 1 条→重复提交→断线重连）。
- 结果：`singleSend=3 singleRecv=3 groupRecv=1 reconnectRecv=1`，重复提交 `第二次=DUPLICATE`，MySQL 写入 6 条消息并推进会话 seq（20047–20050 / 13），WS 断开后 V2 Presence 键自动清除（探针确认 `nightim:presence:v2:1:1`、`1:2` 不存在）；Redis 测试设备注册表项与离线键已清理。
- 实测指标摘录（同一次冒烟、trace=1000 时）：
  - Dispatch：`nightim_dispatch_mq_local_backlog=0.0`、`..._available=1.0`（非 NaN）；`mq_consume_callback_duration_seconds_count{consumer=message}=7`、`consume_events_total=6`、`batch_events_count=7/sum=6`；`shard_duration_seconds_count{op=message}=6`、`shard_online_devices_sum=6`、`shard_registry_devices_sum=13`、`shard_offline_devices_sum=7`；`presence_route_duration_seconds_count{path=v2_batch}=6`、`presence_parse_duration_seconds_count{path=v2_batch}=6`、`presence_device_duration_seconds_count{path=batch}=6`、`offline_write_duration_seconds_count=7`、`grpc_push_targets_total{op=message,status=delivered}=6`；各 `_bucket` 序列已导出。
  - Message：`nightim_message_db_connection_acquire_seconds_count=21`（含 Hikari 连接获取直方图桶）、`send_stage_seconds_count` 中 `select_for_update/message_insert/read_cursor_update/tx_commit/async_queue_wait/member_expansion/mq_publish` 均=6、`mq_publish_total{result=success}=6`、`tx_result_total{result=committed}=6`、`async_rejected_total=0`、`send_duration_seconds_count=7`。
  - Connect：`frame_received_to_forward_seconds_count=7`、`message_grpc_duration_seconds_count{result=ok}=7`、`push_request_duration_seconds_count{misrouted=false}=6`、`ws_write_wait_seconds_count{kind=ack}=7`、`ws_write_out_seconds_count` 中 `ack/ok=7`、`push/ok=6`、`auth/ok=3`、`pong/ok=1`；直方图 `_bucket` 存在。
  - 抽样日志示例（字段已脱敏，无正文/Token）：
    - `PERF_TRACE svc=message phase=persist messageId=156155 seq=20047 copyId=...|S|0 selectLockMs=3 insertMs=49 cursorMs=3`
    - `PERF_TRACE svc=dispatch phase=consume_start consumer=message copyId=...|S|0 startMs=1797340129911` / `consume_end ... messageId=156155 seq=20047 ... durationMs=945 received=1 events=1`
    - `PERF_TRACE svc=dispatch phase=shard op=message messageId=156157 seq=20049 copyId=...|S|0 members=1 onlineDevices=1 registryDevices=2 offlineWrites=1 routeMs=491 deviceMs=14 offlineMs=23 shardMs=536`
    - `PERF_TRACE svc=connect phase=push messageId=... seq=20048 copyId=...|S|0 deviceId=ft-bob status=DELIVERED`

> 以上数值仅证明指标/日志在真实链路（MySQL + MQ + Redis V2 批量 + Connect）中实际产出、修复后的 backlog 不再为 NaN，**不作为本轮性能达标或提升结论**；7 QPS 瓶颈仍以原压测报告与后续受控实验为准。

---

## 9. 部署配置与回滚

### 9.1 部署步骤（环境负责人执行）

1. 用本轮源码重新构建 `connect`、`message`、`dispatch`（`.\build.ps1` 或按模块 `-Module`），产物为对应 `target/*-0.1.0-SNAPSHOT.jar`。
2. 发布前核对 env：`NIGHT_IM_OBSERVABILITY_METRICS_ENABLED=true`（默认）、`NIGHT_IM_OBSERVABILITY_TRACE_SAMPLE_PERMILLE=0`（默认；排障可设 `1`，受控诊断设 `1000`）；`NIGHT_IM_DISPATCH_MESSAGE_CONSUME_THREAD_MIN/MAX` 保持空/0（默认沿用 4/16，本阶段**不修改消费线程**）。
3. 滚动重启 message / dispatch / connect（无需改 MQ topic/消费组、Redis 结构、数据库）。
4. 验证：
   - dispatch `/metrics`：`nightim_dispatch_mq_local_backlog` 为数值（非 NaN），`nightim_dispatch_mq_local_backlog_available=1`；
   - message `/actuator/prometheus`：存在 `nightim_message_send_stage_seconds_bucket`、`nightim_message_db_connection_acquire_seconds_bucket`；`mq_publish_total{result=success}` 随发送增长；
   - dispatch `/metrics`：`nightim_dispatch_mq_callback_active`、`callback_duration/events`、`shard_*`、`offline_write_duration`、`presence_parse_duration`、`grpc_push_targets`；
   - connect `/metrics`：`nightim_connect_frame_received_to_forward`、`message_grpc_duration`、`ws_write_wait/out`、`push_request_duration`。
5. Prometheus 查询示例：`histogram_quantile(0.99, sum by (le,stage) (rate(nightim_message_send_stage_seconds_bucket[1m])))` 等（各 Timer 已导出 `_bucket`）。

### 9.2 回滚

- 首选配置回退：`NIGHT_IM_OBSERVABILITY_METRICS_ENABLED=false`、`NIGHT_IM_OBSERVABILITY_TRACE_SAMPLE_PERMILLE=0` 滚动重启（关闭新增细粒度指标与抽样日志，原有指标/链路不受影响）。
- 必要时镜像回滚到上一版本；本轮无表/Key/协议/线程默认变更，回滚无需数据迁移。`MqBacklogMetrics` 修复属于 Bean 内部实现，关闭新指标开关不影响其基本数值；若需完全恢复旧版本可按常规镜像回滚。

---

## 10. 变更文件清单与提交

### 10.1 变更文件

**common**：新增 `common/.../metrics/PerfTrace.java`、`common/.../presence/PresenceCodecV2.java`、`PresenceValueV2.java`、测试 `PerfTraceTest.java`、`PresenceCodecV2Test.java`；修改 `PresenceKey.java`、`PresenceRoute.java`、`PresenceKeyTest.java`、`RepositoryGuardTest.java`、`common/pom.xml`（Presence V2 基线，本轮为观测补充 PerfTrace）。

**message**：新增 `metrics/MessagePerfMetrics.java`、`metrics/MessageMetricsConfiguration.java`、`config/TimedHikariDataSource.java`；修改 `config/DataSourceConfiguration.java`、`message/service/MessageSendService.java`、`message/service/MessagePersistenceService.java`、`message/service/MessageRecipientExpansionService.java`、`message/mq/RocketMqMessageEventPublisher.java`、`message/mq/MessageMqConfiguration.java`、`grpc/SendMetrics.java`、`src/main/resources/application.yml`；测试新增 `MessagePerfMetricsTest.java`、`MessageInstrumentationTest.java`，适配 `MessageSendServiceTest.java`、`HiddenAssumptionsTest.java`、`MessagePersistenceServiceTest.java`、`MessageRecipientExpansionServiceTest.java`。

**dispatch**：新增 `metrics/DispatchPerfMetrics.java`、`metrics/PresenceReadMetrics.java`（V2 基线）；修改 `metrics/MqBacklogMetrics.java`、`metrics/PresenceReadMetrics.java`、`mq/MessageCreatedConsumer.java`、`mq/MessageRecalledConsumer.java`、`mq/MessageCreatedMqConsumer.java`、`push/PushDispatcher.java`、`push/RecallPushDispatcher.java`、`presence/RedisPresenceRouteLocator.java`、`config/DispatchProperties.java`、`config/DispatchConfiguration.java`、`src/main/resources/application.yml`；测试修改 `MqBacklogMetricsTest.java`、`RocketMqDeadLetterQueueTest.java`，新增 `DispatchPerfMetricsTest.java`、`DispatchMqThreadsTest.java`、`DispatchConsumerInstrumentationTest.java`。

**connect**：新增 `metrics/ConnectPerfMetrics.java`、`netty/WsWriteTrace.java`、`netty/WsWriteTraceHandler.java`；修改 `config/ConnectConfiguration.java`、`netty/WsFrameHandler.java`、`netty/NettyWsServer.java`、`push/ConnectPushService.java`、`src/main/resources/application.yml`；测试新增 `ConnectPerfMetricsTest.java`、`WsWriteTraceHandlerTest.java`。

**文档**：新增 `docs/performance/results/presence-v2/D02-D01/REPORT-D02-D01.md`；修改 `docs/architecture-explainer.md`（Presence V2 基线说明含开关/指标章节）。

### 10.2 Git 提交号

- 当前基线提交：`e8b1deb`（`fix(message): 用值相等判断幂等重试并补充架构技能文档`）。
- 本轮交付提交：见交付回复中的本轮 commit hash（提交范围仅业务源码/配置/测试/本报告；`docs/performance/results` 下 35GB 压测原始结果、`deploy/loadtest` 现场脚本、`.codebuddy`/`.cursor` 未纳入提交）。

---

## 11. 剩余风险与限制

1. **未执行新一轮压测**：本报告不包含 7 QPS 瓶颈最终定位结论；指标已可给出各阶段真实耗时，但仍需在隔离环境按 D02 后续受控实验（如物理机/无 Redis BGSAVE 干扰、JFR）复测并对比。
2. **本地冒烟数据量很小**（9 设备中仅 2 账号在线、消息数 6），不能用于性能推断；仅验证埋点、直方图、日志与 backlog 修复在真实 MySQL/MQ/Redis 链路中生效。
3. **`local_backlog` 是 PushConsumer 本地待消费量**，不是 Broker 位点差；Broker 位点差仍需环境侧 4.9.7 `mqadmin consumerProgress` 或后续接入匹配版本 admin。
4. **Connect 写队列指标为近似拆分**：`WsWriteTrace` 使用 Channel Attribute 在写入前打标，多个并发写同一连接时属性会互相覆盖；采样结果用于定位趋势，不用于精确到单帧的计费。
5. **Connect 本地发送 trace**：`PERF_TRACE` 的推送追踪按目标设备输出（9 台设备会出 9 条），默认抽样 0 不产生日志；高抽样率 + 高频消息时需控制采样千分比，避免日志开销。
6. **未验证 GC 对 Gauge 的线上影响**：修复采用强引用 Bean 作 state + 单测模拟 GC；本地冒烟仅确认数值非 NaN 与 available=1，真实 JVM Full GC 场景需在后续诊断中观察（结构上已消除临时 lambda 被回收路径）。
7. **新增指标开销**：阶段 Timer 在热路径增加少量纳秒计时与 Micrometer 计数，已提供 `metrics-enabled=false` 回退；未做吞吐对照测试。
8. **`nightim.message.send.stage{stage="send_total"}` 枚举保留但未埋点**：总耗时使用既有 `nightim.message.send.duration`；如需 `send_total` 可后续统一埋点或删除该枚举。
9. **可选独立消费线程配置**仅新增配置维度，默认未启用；是否调整线程数属测试/运维后续决策，本阶段禁止修改默认线程。
