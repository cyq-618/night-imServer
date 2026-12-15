# dispatch/ — 消费事件、在线路由与推送

> 仅在本目录生效。设计依据：§5.4、§9.2、§9.4、§10.3。

## 绝对不做
- **不查 `im_group_member`**、不解析群角色、不重新计算「谁该收到」（投递范围由 Message 展开并分片）。
- 不做消息权威持久化、不修改 `im_message`。
- 不把「成员」整体标在线/离线——**在线状态按设备判断**。
（前两条已由 `RepositoryGuardTest` 拦截对 core/message 的依赖）

## 必须
- MQ 是至少一次投递：消费端必须幂等，按 `copy_id` / `client_msg_id` 去重，不能重复推送。
- 在线推送成功 ≠ 设备已接收 ≠ 成员已读，三种状态不要互相推断。
- 离线副本是**设备维度可丢缓存**，可从 `im_message` 回源重建，不要当唯一存储。
- 发送者其他设备仍要收到自己发的消息（走设备推送 / 同步补齐）。
- 始终返回 `CONSUME_SUCCESS`；实时失败靠同步水位补拉，不依赖 MQ 重投；反序列化/投递异常写死信队列供人工检查，不自动重投。
- Broker 未就绪时进程不退出，按 30 秒重试启动。

## 已知限制
- 真实 Broker 积压、大群分片端到端未压测。
- Broker 位点差未实现：rocketmq-tools Admin 与 4.9.7 Broker 不兼容（已移除依赖），不要再用 `DefaultMQAdminExt.examineConsumeStats` 查 4.9.7 Broker。
- 死信只人工排查，不自动重投。
