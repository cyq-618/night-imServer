#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""通过 SFTP 读取远程文件内容，绕过 shell 环境问题。"""
import sys
import paramiko

HOST = "192.168.10.105"
USER = "root"
PASS = "Im@123456"
PORT = 22


def read(remote_path):
    client = paramiko.SSHClient()
    client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
    client.connect(HOST, port=PORT, username=USER, password=PASS, timeout=30)
    sftp = client.open_sftp()
    try:
        with sftp.open(remote_path, "r") as f:
            data = f.read().decode("utf-8", "replace")
        print("===FILE:", remote_path, "===")
        print(data)
    except Exception as e:
        print("===ERROR reading", remote_path, "===", repr(e))
    sftp.close()
    client.close()


if __name__ == "__main__":
    for p in sys.argv[1:]:
        read(p)
