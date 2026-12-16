#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""探测多台 host 的 SSH 登录与环境信息。"""
import sys
import paramiko

PASS = "Im@123456"
PORT = 22


def probe(host):
    client = paramiko.SSHClient()
    client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
    try:
        client.connect(host, port=PORT, username="root", password=PASS, timeout=15)
    except Exception as e:
        print(f"{host}: SSH FAIL {e}")
        return
    stdin, stdout, stderr = client.exec_command(
        "hostname; cat /etc/redhat-release 2>/dev/null; uname -m; free -m | awk '/Mem:/{print $2\" MB mem\"}'; nproc; df -h / | tail -1 | awk '{print \"disk free \"$4}'; which docker 2>/dev/null || echo NO_DOCKER"
    )
    out = stdout.read().decode("utf-8", "replace")
    err = stderr.read().decode("utf-8", "replace")
    print(f"===== {host} =====")
    print(out.strip())
    if err.strip():
        print("[stderr]", err.strip())
    client.close()


if __name__ == "__main__":
    hosts = sys.argv[1:] or ["192.168.10.101", "192.168.10.102", "192.168.10.103", "192.168.10.104"]
    for h in hosts:
        probe(h)
