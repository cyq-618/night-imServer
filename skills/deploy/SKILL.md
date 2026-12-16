---
name: deploy
description: "Use when the user asks to (re)deploy, rebuild, restart, roll out, update, or ship the NightIM services to the host1-4 VMs (keywords: 重新部署, 重新打包部署, 部署四个服务, 部署 gateway/connect/message/dispatch, 上线新版本, 重启服务, redeploy). Runs one self-contained script instead of issuing per-host commands. Covers build -> upload -> image rebuild -> restart -> health check -> rollback."
disable-model-invocation: false
---

# 部署 NightIM 四服务（Docker，5 主机）

把「重新打包部署」收敛为**一次脚本调用**，不要逐台手敲命令、不要反复 grep 探索环境。

## 环境事实（直接使用，不要再去查）

| 服务 | 主机 | IP | 健康检查 |
|------|------|-----|----------|
| message | host3 | 192.168.10.103 | http://127.0.0.1:8084/actuator/health |
| dispatch | host4 | 192.168.10.104 | http://127.0.0.1:9102/health |
| connect | host2 | 192.168.10.102 | http://127.0.0.1:9101/health |
| gateway | host1 | 192.168.10.101 | http://127.0.0.1:8081/actuator/health |

- 部署顺序（脚本内置）：message → dispatch → connect → gateway。
- 远程：jar 在 `/opt/nightim/<service>/`，同目录有 `Dockerfile`，镜像 `nightim-<service>:latest`，systemd 单元 `nightim-<service>`。这些服务器上都已就绪。
- 中间件在 host5（192.168.10.105）：MySQL / Redis / RocketMQ，不随本次部署变动。
- 本机构建：`mvn -DskipTests package`，产物在各模块 `target/<service>-0.1.0-SNAPSHOT.jar`。

## 执行步骤

1. **确认凭据**：脚本从环境变量或 `skills/deploy/deploy-docker.env` 读 `NIGHTIM_SSH_PASSWORD`。
   - 若 `deploy-docker.env` 不存在，先让用户执行 `cp skills/deploy/deploy-docker.env.example skills/deploy/deploy-docker.env` 并填密码。
2. **预检**（不改动任何东西）：
   ```bash
   python skills/deploy/deploy-docker.py --dry-run
   ```
3. **正式部署**：
   ```bash
   python skills/deploy/deploy-docker.py --yes
   ```
   - 只部署部分服务：`--services gateway,message`
   - 跳过构建、直接用现有 jar：`--skip-build`
   - 首次固化主机密钥：`--pin-known-hosts`；之后可加 `--strict-keys` 严格校验
   - 跳过/强制配置体检：`--skip-config-check` / `--strict-config`
4. **看输出**：脚本最后打印 `[OK]/[FAIL]` 汇总。失败时先看是哪个阶段（构建/上传/健康检查），脚本已自动回滚，不要自行逐台 ssh 排查后乱改。

## 配置体检（重要：部署不改 env）

部署脚本**只换 jar/镜像/重启，不会改动服务器上的 `*.env`**（env 是环境状态，改动会被覆盖风险，需单独维护）。
`*.env` 里没显式写的开关会静默走代码默认值——曾出现「镜像已含 Presence V2 代码，但 env 没有 `NIGHT_IM_PRESENCE_*`，实际跑的是 A 组默认 V1/V1/false」导致测试阻塞。
因此脚本部署前会做**配置体检**（`CRITICAL_ENV`）：检查远端 `.env` 是否包含关键开关，缺失则 `[WARN]`；加 `--strict-config` 则直接阻断。

- 当前 `CRITICAL_ENV`：connect 需 `NIGHT_IM_PRESENCE_WRITE_MODE`；dispatch 需 `NIGHT_IM_PRESENCE_READ_MODE`、`NIGHT_IM_PRESENCE_BATCH_ENABLED`。
- 需要切换 Presence 模式时（测试 C 组）：改 connect/dispatch 的 `.env` 后重启对应服务（见下方命令），部署脚本不会代劳。
- 改变换组（示例 C 组）：
  ```bash
  # host2 connect.env：NIGHT_IM_PRESENCE_WRITE_MODE=V2
  # host4 dispatch.env：NIGHT_IM_PRESENCE_READ_MODE=V2、NIGHT_IM_PRESENCE_BATCH_ENABLED=true
  # 然后 systemctl restart nightim-connect / nightim-dispatch
  ```

## 说明

- 脚本已实现：构建（clean 失败自动降级增量）、原子替换 jar、自动备份、健康检查失败自动回滚、悬空镜像清理、配置体检、明确退出码（0/1/2）。
- 构建若报 `protoc-dependencies` 或 `target` 被占用，是 VS Code Java 语言服务器锁目录，属正常现象，脚本已用增量构建兜底。
- 凭据文件 `deploy-docker.env` 与 `known_hosts` 已在 `.gitignore`，不会误提交。
