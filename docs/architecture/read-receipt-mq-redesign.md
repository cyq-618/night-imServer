# 已读回执改版：长连接上报 + MQ senderId 分区 + 一分钟窗口

> 状态：**方案已定案（2026-12-08），待实现**。本文档是代码改动的唯一实现规格，其他会话按本文档改代码。
> 权威设计文档 `tob_im_architecture_design_reviewed_2026-11-28.md` 中与本方案冲突的已读描述，以本文件为准（§7.2 / §9.4 待同步更新）。

## 1. 决策记录

- 上报通道：**取消 HTTP 上报**，改客户端合并 + WebSocket 长连接上报。
- 幂等：**Java Set（批内去重）+ readArray 并集（跨批/重投去重）**，不建独立幂等表。同一次上报的所有重试（客户端重发、MQ 重投）最终合并进同一成员 ID，不重复增加人数。
- 分区键：`tenantId:senderId`（哈希到同一 partition，天然串行 + 按发送者批量写库）。
- 合并窗口：消费端 60 秒（或 500 事件，先到先刷）攒批后落库。
- 已认代价：① 已读名单最长延迟 1 分钟（含 1:1）；② 活跃发送者单 partition 热点；③ senderId 来自客户端上报，消费端与 `im_message.sender_member_id` 比对，不一致的事件丢弃（该条已读不生效，客户端重试带对的值）；④ 客户端需维护本地待发队列。
- 名单表 `im_message_read_receipt`（V9，每消息一行 `read_members` JSON 数组）**零改动**；数据库零改动。

## 2. 目标链路

```text
前端：本地攒已读 1~3s，≤200 条/帧，items 带 senderId（取自服务端推送/同步载荷）
  ↓ WS 命令 17 READ_RECEIPT_BATCH
Connect：校验形状/大小/鉴权身份，拼 key = tenantId:senderId，直投 MQ
  ↓ 投递成功即回命令 18 READ_RECEIPT_ACK（不等落库）
MQ topic: im-read-receipt，8 队列，key = tenantId:senderId 哈希选队列
  ↓
消费端（Message，group: night-im-message-read-receipt）收到事件：
  ├─ ① 校验：消息存在、senderId 与 im_message.sender_member_id 一致、读者是会话成员、
  │       非发送者本人；无效丢弃并计数
  ├─ ② 立即推 last_read_seq 水位（红点不等窗口；GREATEST 幂等，会话不同行无热点）
  └─ ③ 名单进内存 buffer：key=(tenantId, senderId)，内层 Map<messageId, Set<readerId>>
        flush 条件：满 60s 或满 500 事件，先到先刷
        flush 一个事务按 messageId 分组：
          行不存在 INSERT IGNORE，行存在 SELECT ... FOR UPDATE → Set 并集 → UPDATE
  ↓ flush 成功后才 ACK MQ 消息（崩溃/重平衡重投，不丢）
```

关键点：**校验、水位、落库全部在消费端**，Connect 零 hop 直投 MQ。红点延迟 = MQ 消费延迟（毫秒级）；名单延迟 ≤ 60s。幂等靠两层：批内 Set 去重 + flush 时 `FOR UPDATE` 读最新数组做并集（跨批/重投的重复成员不会重复追加）。

## 3. WS 协议（proto 改动）

`common/src/main/proto/im/ws/v1/ws_protocol.proto`：

- 命令枚举新增：`READ_RECEIPT_BATCH = 17;`、`READ_RECEIPT_ACK = 18;`；命令 14 保持 `reserved`，禁止复用。
- body oneof：原 `ReadReceipt read_receipt = 18;` 改为 `reserved 18;`；新增 `ReadReceiptBatch read_receipt_batch = 21;`、`ReadReceiptAck read_receipt_ack = 22;`。
- 消息定义：

```proto
message ReadReceiptBatch {
  string conversation_id = 1;
  repeated ReadReceiptItem items = 2;   // 单帧 ≤ 200
}
message ReadReceiptItem {
  string message_id = 1;   // message_uuid
  uint64 sender_id = 2;    // 发送者成员 ID，来自服务端下发消息载荷
  uint64 seq = 3;
}
message ReadReceiptAck {
  uint32 accepted_count = 1;  // 已投递 MQ 的条数
}
```

- `protocol_version` 不变（仍为 1）；旧客户端忽略未知命令。
- 客户端规则：本地持久化未 ACK 项；收到 ACK 才删；断线重连后重发；重复上报幂等（Set 并集）。

## 4. MQ 事件结构

topic `im-read-receipt`（8 队列，topic 需创建），事件 JSON：

```json
{
  "tenantId": 1001,
  "senderId": 12,
  "readerId": 88,
  "conversationId": 200,
  "messageId": "m-1",
  "seq": 101
}
```

一条事件 = 一个读者读了一条消息。发送时用 `MessageQueueSelector` 按 `tenantId:senderId` 哈希选队列：

```java
String key = tenantId + ":" + senderId;
producer.send(message, (queues, msg, k) ->
        queues.get(Math.floorMod(k.hashCode(), queues.size())), key);
```

## 5. 实现要点

### 5.1 Connect

- `WsFrameHandler` 新增命令 17 分支：校验形状（items 非空、≤200、message_id 非空、sender_id>0、seq>0），身份只取鉴权上下文（tenant_id / member_id = readerId），非法项跳过，全非法不回 ACK。
- 发布 MQ：复用/新建 `ReadReceiptMqPublisher`；发送成功回调写 `READ_RECEIPT_ACK`；失败回 `ERROR`（可重试），**EventLoop 不阻塞**（异步发送）。
- MQ 默认关闭开关（参照 `nightim.message.mq.enabled` 模式）：`nightim.connect.read-receipt.mq.enabled`，关闭时回 ACK 但丢弃并告警（或直接回 ERROR 让客户端重试，实现时二选一并写注释）。

### 5.2 Message 消费端

- 消费配置：`nightim-message-read-receipt` group、batch 200、消费线程 4~8、`im-read-receipt` topic。
- buffer：普通 `ConcurrentHashMap<(tenantId,senderId), BufferEntry{Map<messageId, Set<readerId>>, firstSeenAt}>`（单队列单线程消费，并发主要在 flush 定时器，用锁或每线程独立 buffer + 定时扫描，实现时任选，注释说明）。
- flush 调度：独立调度器（registry 规范）每 5s 扫一次，超 60s 或 500 事件的 buffer 移出并 flush；buffer 总量设上限，满则提前 flush（不丢只提前）。
- flush 事务：按 messageId 分组；行不存在 `INSERT IGNORE` 建行；已存在 `SELECT ... FOR UPDATE` → 应用层 Set 并集 → 整数组写回。禁止事务内网络调用。
- **MQ ACK 时机**：listener 内攒进 buffer，**flush 成功后才返回 CONSUME_SUCCESS**；flush 失败返回 RECONSUME_LATER。消费中暂停条件：buffer 超上限时 `suspend` 消费（`setSuspendCurrentQueueTimeMillis` 或等价），flush 后恢复。
- 优雅停机：停消费 → flush 全部 buffer → 退出（接入现有 SmartLifecycle）。
- 水位：校验通过后立即 `advance(tenantId, conversationId, readerId, seq)`（复用 `ConversationReadCursorService`），幂等 GREATEST。

### 5.3 校验规则（消费端）

无效事件丢弃并计数 `nightim.read_receipt.invalid_event_dropped{reason}`：

- 消息不存在（按 message_uuid 查 `im_message`）；
- **senderId 与 `im_message.sender_member_id` 不一致**（防客户端传错/伪造分区键）；
- 会话不存在或非 ACTIVE；
- reader 不是会话成员；
- `sender_member_id == readerId`（本人消息不记已读）。

### 5.4 幂等（不建独立幂等表）

- 批内：Java `Set<readerId>` 去重；
- 跨批 / 重投：flush 时 `SELECT ... FOR UPDATE` 读最新数组做 Set 并集，重复成员不会重复追加；
- 水位：`GREATEST` 只升不降；
- 不建三元组幂等表 / 独立幂等状态机（符合工程铁律）。

## 6. 下线 HTTP 上报

| 删除 | 保留 |
|---|---|
| Gateway `POST /api/v1/conversations/{id}/read-receipts` 及 client 调用 | Gateway `GET /api/v1/messages/{id}/read-receipts` 查询 |
| Message 内部 `POST /internal/.../read-receipts` controller | `GET /internal/.../unread`、`POST .../conversations/{id}/read` |
| `ReadReceiptService.report` 的同步写名单逻辑 | `ReadReceiptService.list`、`ConversationReadCursorService` |

过渡：WS 命令 17 与 HTTP 并存一个版本，HTTP 调用量指标归零后删除；`recordedCount` 语义随之下线。

## 7. 指标

- `nightim.read_receipt.publish_failed`（Connect 投 MQ 失败）
- `nightim.read_receipt.invalid_event_dropped{reason}`
- `nightim.read_receipt.buffer.size`（Gauge）、`buffer.flush.latency`（P99）
- 名单延迟：事件时间 → 落库时间
- MQ 消费 lag

## 8. 测试与验收

1. 单测：buffer 分组、60s/500 触发 flush、重复事件幂等、非法事件丢弃分类。
2. MySQL IT：两成员并发事件合并后 `readCount=2`；重复投递仍为 2；`FOR UPDATE` 防覆盖。
3. MQ IT（需 `NIGHT_IM_MQ_NAMESRV`）：999 事件 → 最终 `JSON_LENGTH(read_members)=999`；消费中途 kill 实例 → 重投不丢不重。
4. 验收 SQL：

```sql
SELECT message_id, JSON_LENGTH(read_members)
FROM im_message_read_receipt WHERE tenant_id=? AND message_id=?;
```

5. 压测：1000 人群 999 人同秒已读 → 名单最终 999 人、写库次数 ≈ 5、名单延迟 ≤ 60s。

## 9. 影响面

- 服务：Connect（命令处理 + MQ 发布）、Message（消费端 + 水位）、Gateway（删上报接口）；Dispatch、Core 不动。
- 客户端：已读上报从 HTTP 改 WS 命令 17；需实现本地待发队列、ACK 处理、断线重发。
- 文档：`docs/api/websocket-protocol.md`、`docs/frontend/*`、`connect/AGENTS.md`、`message/AGENTS.md`、根 `AGENTS.md` 状态表；设计文档 §7.2/§9.4 同步。
- 压测：需真实 MySQL/RocketMQ 环境。

## 10. 实施顺序

1. proto + 协议文档：命令 17/18；
2. Connect：frame 处理 + MQ 发布 + ACK 回帧 + 指标；
3. Message：消费端（校验/水位/buffer/flush/优雅停机）；
4. 并跑一个版本，指标确认 HTTP 上报归零；
5. 删除 HTTP 上报链路；
6. 压测与文档收尾。

## 11. 提交拆分建议

- `feat(connect): 已读上报改 WS 命令 17 直投 MQ`
- `feat(message): 已读回执 MQ 消费端 60s 攒批落库`
- `refactor(gateway): 下线已读 HTTP 上报`（最后做，附 HTTP 归零指标证据）
