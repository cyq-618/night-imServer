#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""SSH 执行远程命令并返回 stdout/stderr，便于在 host5 上安装软件。"""
import sys
import paramiko

HOST = "192.168.10.105"
USER = "root"
PASS = "Im@123456"
PORT = 22


def run(cmd, timeout=300):
    client = paramiko.SSHClient()
    client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
    client.connect(HOST, port=PORT, username=USER, password=PASS, timeout=30)
    stdin, stdout, stderr = client.exec_command(cmd, timeout=timeout)
    out = stdout.read().decode("utf-8", "replace")
    err = stderr.read().decode("utf-8", "replace")
    code = stdout.channel.recv_exit_status()
    client.close()
    return code, out, err


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "echo ok"
    timeout = int(sys.argv[2]) if len(sys.argv) > 2 else 300
    code, out, err = run(cmd, timeout)
    sys.stdout.write("===STDOUT===\n" + out)
    if err:
        sys.stdout.write("===STDERR===\n" + err)
    sys.stdout.write("===EXIT===\n" + str(code) + "\n")
    sys.exit(0)
