#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""对指定 host 执行远程命令并返回 stdout/stderr。用法：rexec.py <host> <command> [timeout]"""
import sys
import paramiko

PASS = "Im@123456"
PORT = 22


def run(host, cmd, timeout=300):
    client = paramiko.SSHClient()
    client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
    client.connect(host, port=PORT, username="root", password=PASS, timeout=30)
    stdin, stdout, stderr = client.exec_command(cmd, timeout=timeout)
    out = stdout.read().decode("utf-8", "replace")
    err = stderr.read().decode("utf-8", "replace")
    code = stdout.channel.recv_exit_status()
    client.close()
    return code, out, err


if __name__ == "__main__":
    host = sys.argv[1]
    cmd = sys.argv[2] if len(sys.argv) > 2 else "echo ok"
    timeout = int(sys.argv[3]) if len(sys.argv) > 3 else 300
    code, out, err = run(host, cmd, timeout)
    sys.stdout.write("===STDOUT===\n" + out)
    if err:
        sys.stdout.write("===STDERR===\n" + err)
    sys.stdout.write("===EXIT===\n" + str(code) + "\n")
