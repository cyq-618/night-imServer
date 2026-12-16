#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
NightIM 四服务 Docker 一键部署脚本（自包含，不依赖 deploy/ 目录）。

完整流程：
  预检 -> 构建 -> 上传(原子替换) -> 重建镜像 -> 重启 -> 健康检查 -> 失败回滚 -> 汇总

安全设计：
  * 密码不硬编码：从环境变量或本目录 deploy-docker.env 读取，绝不打印到日志。
  * 原子替换 jar：先传 <jar>.new 再 mv 覆盖，避免运行中进程读到半个文件。
  * 自动备份 + 失败回滚：替换前备份 <jar>.bak-<时间戳>，健康检查失败自动回滚。
  * 依赖顺序滚动：message -> dispatch -> connect -> gateway，任一失败即停止。
  * 幂等：可重复执行；--dry-run 只预检、不改任何东西。
  * 明确退出码：0 全成功 / 1 有失败 / 2 环境或参数错误。

用法：
  set NIGHTIM_SSH_PASSWORD=****        (Windows)
  export NIGHTIM_SSH_PASSWORD=****     (Linux/macOS)
  python skills/deploy/deploy-docker.py --dry-run
  python skills/deploy/deploy-docker.py --yes
  python skills/deploy/deploy-docker.py --services gateway,message --skip-build --yes
"""
import argparse
import glob
import os
import shlex
import subprocess
import sys
import time

try:
    import paramiko
except ImportError:  # pragma: no cover
    sys.stderr.write("[FAIL] 缺少 paramiko 依赖：请先执行 pip install paramiko\n")
    sys.exit(2)

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.abspath(os.path.join(SCRIPT_DIR, "..", ".."))
ENV_FILE = os.path.join(SCRIPT_DIR, "deploy-docker.env")
KNOWN_HOSTS = os.path.join(SCRIPT_DIR, "known_hosts")

REMOTE_BASE = "/opt/nightim"
DEPLOY_ORDER = ["message", "dispatch", "connect", "gateway"]

SERVICES = {
    "message": {
        "host": "192.168.10.103",
        "health": "http://127.0.0.1:8084/actuator/health",
        "unit": "nightim-message",
        "image": "nightim-message:latest",
    },
    "dispatch": {
        "host": "192.168.10.104",
        "health": "http://127.0.0.1:9102/health",
        "unit": "nightim-dispatch",
        "image": "nightim-dispatch:latest",
    },
    "connect": {
        "host": "192.168.10.102",
        "health": "http://127.0.0.1:9101/health",
        "unit": "nightim-connect",
        "image": "nightim-connect:latest",
    },
    "gateway": {
        "host": "192.168.10.101",
        "health": "http://127.0.0.1:8081/actuator/health",
        "unit": "nightim-gateway",
        "image": "nightim-gateway:latest",
    },
}

# 配置体检：这些关键开关若在远端 .env 中缺失，Spring 会静默走代码默认值，
# 可能导致"镜像已含新代码但新特性未启用"。部署前检查，缺失则告警
# （--strict-config 时阻断部署，--skip-config-check 可跳过）。
CRITICAL_ENV = {
    "connect": ["NIGHT_IM_PRESENCE_WRITE_MODE"],
    "dispatch": ["NIGHT_IM_PRESENCE_READ_MODE", "NIGHT_IM_PRESENCE_BATCH_ENABLED"],
}


def log(tag, msg):
    print("{:<7}{}".format("[" + tag + "]", msg), flush=True)


def load_env_file(path):
    data = {}
    if not os.path.exists(path):
        return data
    with open(path, "r", encoding="utf-8") as fh:
        for raw in fh:
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            data[key.strip()] = value.strip().strip('"').strip("'")
    return data


def resolve_credentials():
    file_env = load_env_file(ENV_FILE)

    def pick(key, default=None):
        return os.environ.get(key) or file_env.get(key) or default

    user = pick("NIGHTIM_SSH_USER", "root")
    password = pick("NIGHTIM_SSH_PASSWORD", None)
    port = int(pick("NIGHTIM_SSH_PORT", "22"))
    return user, password, port


def find_local_jar(service):
    pattern = os.path.join(REPO_ROOT, service, "target", service + "-*.jar")
    jars = [p for p in glob.glob(pattern) if not p.endswith(".original")]
    if not jars:
        return None
    return max(jars, key=os.path.getmtime)


def make_client(host, user, password, port, known_hosts, strict_keys):
    client = paramiko.SSHClient()
    if strict_keys:
        if not os.path.exists(known_hosts):
            raise RuntimeError("开启 --strict-keys 但缺少 known_hosts：%s" % known_hosts)
        client.load_host_keys(known_hosts)
        client.set_missing_host_key_policy(paramiko.RejectPolicy())
        policy = "strict"
    else:
        client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
        policy = "tofu"
    client.connect(
        host,
        port=port,
        username=user,
        password=password,
        timeout=30,
        banner_timeout=30,
        auth_timeout=30,
        allow_agent=False,
        look_for_keys=False,
    )
    return client, policy


def pin_host_key(client, host, port, known_hosts):
    key = client.get_transport().get_remote_server_key()
    hostkeys = paramiko.HostKeys()
    if os.path.exists(known_hosts):
        hostkeys.load(known_hosts)
    hostkeys.add(host, key.get_name(), key)
    hostkeys.save(known_hosts)


def exec_cmd(client, cmd, timeout=300):
    stdin, stdout, stderr = client.exec_command(cmd, timeout=timeout)
    out = stdout.read().decode("utf-8", "replace")
    err = stderr.read().decode("utf-8", "replace")
    rc = stdout.channel.recv_exit_status()
    return rc, out, err


def sftp_put(client, local_path, remote_path):
    sftp = client.open_sftp()
    try:
        sftp.put(local_path, remote_path)
    finally:
        sftp.close()


def wait_health(client, url, timeout_seconds):
    deadline = time.time() + timeout_seconds
    last = ""
    q = shlex.quote(url)
    while time.time() < deadline:
        rc, out, err = exec_cmd(client, "curl -fsS --max-time 3 %s" % q)
        if rc == 0:
            return True, out.strip()
        last = (err or out).strip()
        time.sleep(2)
    return False, last


def run_build(clean):
    # Windows 上 mvn 是 mvn.cmd 批处理，subprocess 不加 shell 会 WinError 2。
    # 统一走 shell 命令字符串，跨平台可靠。
    mvn = "mvn.cmd" if os.name == "nt" else "mvn"
    if clean:
        log("STEP", "构建：mvn clean package")
        if subprocess.run("%s -q clean -DskipTests package" % mvn, shell=True,
                          cwd=REPO_ROOT).returncode == 0:
            return True
        log("WARN", "clean 构建失败(可能是 IDE 占用 target)，降级为增量构建重试")
    log("STEP", "构建：mvn package（增量）")
    if subprocess.run("%s -q -DskipTests package" % mvn, shell=True, cwd=REPO_ROOT).returncode != 0:
        log("FAIL", "Maven 构建失败")
        return False
    return True


def check_config(client, name, remote_dir, strict):
    """配置体检：检查远端 .env 是否写了关键开关。返回 False 表示应阻断部署。"""
    required = CRITICAL_ENV.get(name)
    if not required:
        return True
    env_path = "%s/%s.env" % (remote_dir, name)
    rc, out, err = exec_cmd(client, "cat %s" % shlex.quote(env_path))
    if rc != 0:
        log("WARN", "%s 读取远端 env 失败（%s），跳过配置体检" % (name, err.strip()))
        return True
    present = set()
    for line in out.splitlines():
        s = line.strip()
        if s and not s.startswith("#") and "=" in s:
            present.add(s.split("=", 1)[0].strip())
    missing = [k for k in required if k not in present]
    if not missing:
        log("OK", "%s 配置体检通过（关键开关已显式配置）" % name)
        return True
    msg = ("%s 配置体检：.env 缺少关键开关 %s，将落回代码默认值"
           "（旧行为/新特性不生效）" % (name, ", ".join(missing)))
    if strict:
        log("FAIL", msg + "；--strict-config 下阻断部署")
        return False
    log("WARN", msg + "；补齐后重启，或加 --strict-config 强制阻断")
    return True


def deploy_service(name, cfg, creds, args, local_jar):
    user, password, port = creds
    host = cfg["host"]
    remote_dir = "%s/%s" % (REMOTE_BASE, name)
    jar_name = os.path.basename(local_jar)
    remote_jar = "%s/%s" % (remote_dir, jar_name)
    remote_new = remote_jar + ".new"
    stamp = time.strftime("%Y%m%d-%H%M%S")
    remote_bak = "%s.bak-%s" % (remote_jar, stamp)

    log("STEP", "%s 连接 %s" % (name, host))
    client, policy = make_client(host, user, password, port, args.known_hosts, args.strict_keys)
    if policy == "tofu":
        log("WARN", "%s 首次信任主机密钥(TOFU)；可用 --pin-known-hosts 固化后改用 --strict-keys" % host)
    if args.pin_known_hosts:
        pin_host_key(client, host, port, args.known_hosts)
        log("OK", "%s 主机密钥已写入 %s" % (host, args.known_hosts))

    try:
        rc, _, err = exec_cmd(client, "mkdir -p %s" % shlex.quote(remote_dir))
        if rc != 0:
            raise RuntimeError("创建远程目录失败: %s" % err.strip())

        rc, _, _ = exec_cmd(client, "test -f %s/Dockerfile" % shlex.quote(remote_dir))
        if rc != 0:
            raise RuntimeError("远程缺少 Dockerfile：%s/Dockerfile" % remote_dir)

        rc, _, err = exec_cmd(client, "docker version >/dev/null 2>&1")
        if rc != 0:
            raise RuntimeError("远程 docker 不可用: %s" % err.strip())

        if not args.skip_config_check:
            if not check_config(client, name, remote_dir, args.strict_config):
                return False, "config check failed: 远端 .env 缺少关键开关"

        log("STEP", "%s 上传 %s" % (host, jar_name))
        sftp_put(client, local_jar, remote_new)

        exec_cmd(client, "cd %s && cp -p %s %s 2>/dev/null || true"
                 % (shlex.quote(remote_dir), shlex.quote(jar_name), shlex.quote(os.path.basename(remote_bak))))
        rc, _, err = exec_cmd(client, "mv -f %s %s"
                              % (shlex.quote(remote_new), shlex.quote(remote_jar)))
        if rc != 0:
            raise RuntimeError("替换 jar 失败: %s" % err.strip())

        log("STEP", "%s 重建镜像 %s" % (host, cfg["image"]))
        rc, out, err = exec_cmd(
            client,
            "cd %s && docker build -t %s . 2>&1 | tail -3"
            % (shlex.quote(remote_dir), shlex.quote(cfg["image"])),
            timeout=900,
        )
        if rc != 0:
            raise RuntimeError("docker build 失败: %s" % (err or out).strip())
        log("OK", "%s 镜像构建完成" % host)

        log("STEP", "%s 重启 %s" % (host, cfg["unit"]))
        rc, _, err = exec_cmd(client, "systemctl restart %s" % shlex.quote(cfg["unit"]))
        if rc != 0:
            raise RuntimeError("systemctl restart 失败: %s" % err.strip())

        time.sleep(args.settle_seconds)
        ok, detail = wait_health(client, cfg["health"], args.health_timeout)
        if ok:
            log("OK", "%s 健康检查通过" % host)
            return True, None

        log("FAIL", "%s 健康检查失败：%s，开始回滚" % (host, detail))
        rc, _, _ = exec_cmd(client, "test -f %s" % shlex.quote(remote_bak))
        if rc == 0:
            exec_cmd(client, "cd %s && cp -p %s %s"
                     % (shlex.quote(remote_dir), shlex.quote(os.path.basename(remote_bak)),
                        shlex.quote(jar_name)))
            exec_cmd(client, "cd %s && docker build -t %s . >/dev/null 2>&1"
                     % (shlex.quote(remote_dir), shlex.quote(cfg["image"])), timeout=900)
            exec_cmd(client, "systemctl restart %s" % shlex.quote(cfg["unit"]))
            log("WARN", "%s 已回滚到备份 jar 并重启" % host)
        else:
            log("WARN", "%s 未找到备份 jar，无法自动回滚" % host)
        return False, "health check failed: %s" % detail

    finally:
        client.close()


def main():
    parser = argparse.ArgumentParser(description="NightIM 四服务 Docker 一键部署")
    parser.add_argument("--services", default=",".join(DEPLOY_ORDER),
                        help="逗号分隔，顺序无关；默认全部")
    parser.add_argument("--skip-build", action="store_true", help="跳过 Maven 构建，直接用现有 jar")
    parser.add_argument("--clean", action="store_true", help="构建前先 mvn clean（可能被 IDE 锁）")
    parser.add_argument("--yes", action="store_true", help="跳过交互确认")
    parser.add_argument("--dry-run", action="store_true", help="只做预检与计划打印")
    parser.add_argument("--no-prune", action="store_true", help="部署后不清理悬空镜像")
    parser.add_argument("--known-hosts", default=KNOWN_HOSTS, help="known_hosts 路径")
    parser.add_argument("--strict-keys", action="store_true", help="强制校验 known_hosts")
    parser.add_argument("--pin-known-hosts", action="store_true", help="把本次主机密钥写入 known_hosts")
    parser.add_argument("--settle-seconds", type=int, default=15, help="重启后等待秒数")
    parser.add_argument("--health-timeout", type=int, default=90, help="健康检查最长等待秒数")
    parser.add_argument("--skip-config-check", action="store_true", help="跳过部署前的配置体检")
    parser.add_argument("--strict-config", action="store_true", help="配置体检不通过时阻断部署")
    args = parser.parse_args()

    requested = [s.strip() for s in args.services.split(",") if s.strip()]
    unknown = [s for s in requested if s not in SERVICES]
    if unknown:
        log("FAIL", "未知服务：%s（可选：%s）" % (",".join(unknown), ",".join(DEPLOY_ORDER)))
        return 2

    selected = [s for s in DEPLOY_ORDER if s in requested]
    user, password, port = resolve_credentials()
    if not password:
        log("FAIL", "未设置 SSH 密码：请设置环境变量 NIGHTIM_SSH_PASSWORD 或写入 %s" % ENV_FILE)
        return 2

    log("STEP", "目标服务：%s" % " -> ".join(selected))
    log("STEP", "远程根目录：%s   SSH 用户：%s" % (REMOTE_BASE, user))

    plans = []
    for name in selected:
        cfg = SERVICES[name]
        jar = find_local_jar(name)
        plans.append((name, cfg, jar))
        if jar is None:
            log("WARN", "%s 本地暂无 jar（将依赖构建产物）" % name)
        else:
            log("OK", "%s 本地 jar：%s" % (name, os.path.relpath(jar, REPO_ROOT)))

    if args.dry_run:
        log("STEP", "dry-run：以下为计划，不执行任何变更")
        for name, cfg, jar in plans:
            log("PLAN", "%s -> %s  镜像 %s  重启 %s  健康 %s"
                % (name, cfg["host"], cfg["image"], cfg["unit"], cfg["health"]))
        return 0

    if not args.yes:
        log("WARN", "即将对以上主机执行构建/上传/重启，输入 yes 继续：")
        if input().strip() != "yes":
            log("FAIL", "已取消")
            return 2

    if not args.skip_build:
        if not run_build(args.clean):
            return 1
        plans = [(name, cfg, find_local_jar(name)) for name, cfg, _ in plans]

    for name, cfg, jar in plans:
        if jar is None:
            log("FAIL", "%s 找不到可部署 jar，中止" % name)
            return 1

    results = []
    for name, cfg, jar in plans:
        try:
            ok, err = deploy_service(name, cfg, (user, password, port), args, jar)
        except Exception as exc:  # noqa: BLE001
            log("FAIL", "%s 部署异常：%s" % (name, exc))
            ok, err = False, str(exc)
        results.append((name, cfg["host"], ok, err))
        if not ok:
            log("FAIL", "%s 部署失败，按依赖顺序停止后续服务" % name)
            break

    if not args.no_prune:
        for name, cfg, _ in plans:
            try:
                client, _ = make_client(cfg["host"], user, password, port, args.known_hosts, args.strict_keys)
                exec_cmd(client, "docker image prune -f >/dev/null 2>&1")
                client.close()
            except Exception:  # noqa: BLE001
                pass

    log("STEP", "部署汇总：")
    all_ok = True
    for name, host, ok, err in results:
        if ok:
            log("OK", "%-9s %s  成功" % (name, host))
        else:
            all_ok = False
            log("FAIL", "%-9s %s  失败：%s" % (name, host, err))

    processed = {r[0] for r in results}
    skipped = [s for s in selected if s not in processed]
    if skipped:
        all_ok = False
        log("WARN", "未执行(因前序失败而跳过)：%s" % ",".join(skipped))

    return 0 if all_ok else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        log("FAIL", "被用户中断")
        sys.exit(1)
