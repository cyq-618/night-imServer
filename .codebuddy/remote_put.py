#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""通过 SFTP 上传本地文件到远程 host5，避免 shell 转义问题。"""
import sys
import paramiko

HOST = "192.168.10.105"
USER = "root"
PASS = "Im@123456"
PORT = 22


def put(local_path, remote_path, mode=None):
    client = paramiko.SSHClient()
    client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
    client.connect(HOST, port=PORT, username=USER, password=PASS, timeout=30)
    sftp = client.open_sftp()
    sftp.put(local_path, remote_path)
    if mode is not None:
        sftp.chmod(remote_path, mode)
    sftp.close()
    client.close()
    print("UPLOADED", local_path, "->", remote_path, "mode", mode)


if __name__ == "__main__":
    local = sys.argv[1]
    remote = sys.argv[2]
    mode = int(sys.argv[3], 8) if len(sys.argv) > 3 else None
    put(local, remote, mode)
