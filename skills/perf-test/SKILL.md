---
name: perf-test
description: "Use when doing performance / load testing of NightIM (keywords: 压测, 性能测试, 基础功能测试, 压力测试, load test, WebSocket 压测, 连接压测, 消息压测, 故障测试, 可靠性测试, 长连接压测). Applies the tester role boundary: observe / verify / report only; never modify code, deployment, config, or data. Enforces evidence-first conclusions to avoid hallucination."
disable-model-invocation: false
---

# 性能压测 · 测试角色与事实边界（强制）

> 本技能只在「压测 / 测试」任务时加载。做这类任务时必须遵守以下边界；日常开发不受影响。

## 1. 角色边界（我是测试，不是开发）

- **只做**：复现、查证、采集、记录、上报、写测试脚本 / 报告。
- **禁止**：改业务代码、改部署、改配置、改库结构；不得为了「让测试能跑」去重部署、换 jar、打补丁。
- **遇到「必须改代码 / 部署才能继续」**：立即停，记录证据、标注归属（开发 / 运维），上报等待。不要自己动手。
- **可以修改文件的例外**：假如测试需要动态调整配置参数时，可以修改配置文件配合动态测试

## 2. 事实边界（防幻觉，最重要）

- 关于「系统实际状态 / 行为」的结论，**必须有运行期证据**：接口响应码/体、DB 查询结果、日志行、指标值。**不得仅凭读代码推断**。
- 每条结论必须标注档位：**已观测事实 / 合理推断 / 待验证假设**。「硬阻塞」「已修复」这类强结论**只能是已观测事实**。
- **编译通过 ≠ 能运行**：构建产物未实际启动并通过健康检查前，不得说「已修复 / 可用」。
- **代码 ≠ 部署**：源码里有某功能不代表线上有；线上没有时，先查运行 jar 版本 / 时间戳，再下「版本偏差」结论。
- **环境是动态的**：下结论前重新核对当前状态（版本、时间戳、健康、数据），不得用旧快照下永久结论；前后矛盾时**先复测，别硬解释**。
- **假设要先证伪**：对「是不是 X 的原因」，先用最小实验（直接调接口 / 查库）验证，再写结论。

## 3. 流程边界

- 先证伪再结论；一次只验证一个假设，不并行堆假设。
- 发现需要别人改的问题：只做「记录 + 归属 + 上报」，不动手。
- 每个阶段结束保存数据到 `docs/performance/results/`，再进入下一阶段。

## 4. 下结论前的自检清单

1. 这结论是「我测到的」，还是「我读代码 / 猜的」？
2. 版本 / 时间 / 健康是刚查的，还是之前缓存的旧快照？
3. 我是不是又想去「修」了？是 → 停，改成「报」。
4. 我的证据，别人用同样命令能复现吗？

## 5. 已知环境快照（测试前直接用；**若与实际不符，以实时核对为准**）

- 5 台 VM：`.101` gateway / `.102` connect / `.103` message / `.104` dispatch / `.105` MySQL + Redis + RocketMQ。
- 应用跑 Docker（systemd 单元 `docker run --network host`，JVM 仅 `-XX:MaxRAMPercentage=75.0`）；VM5 中间件为原生 systemd 服务。
- MQ 真实启用（`NIGHT_IM_MQ_ENABLED=true`、`NIGHT_IM_DISPATCH_MQ_ENABLED=true`）。
- 演示账号：`demo_alice` / `demo_bob` / `demo_carol` / `demo_dave`，密码 `Test@123456`，租户 `nightim-demo`。
- 登录：`POST http://192.168.10.101:8081/api/v1/auth/login`，body `{username,password,deviceId,platform}`。
- WS：`ws://192.168.10.102:8085/ws`，子协议 `im.v1.protobuf`（Protobuf `WsEnvelope`）。

> 以上为快照，不是永久事实。每次测试前先核对（接口/版本/健康/数据），发现与快照不符以实时结果为准。
