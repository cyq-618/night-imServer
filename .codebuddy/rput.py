#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""通过 SFTP 上传本地文件到指定 host。用法：rput.py <host> <local> <remote> [mode-octal]"""
import sys
import paramiko

PASS = "Im@123456"
PORT = 22


def put(host, local_path, remote_path, mode=None):
    client = paramiko.SSHClient()
    client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
    client.connect(host, port=PORT, username="root", password=PASS, timeout=30)
    sftp = client.open_sftp()
    sftp.put(local_path, remote_path)
    if mode is not None:
        sftp.chmod(remote_path, mode)
    sftp.close()
    client.close()
    print("UPLOADED", local_path, "->", host + ":" + remote_path, "mode", mode)


if __name__ == "__main__":
    host = sys.argv[1]
    local = sys.argv[2]
    remote = sys.argv[3]
    mode = int(sys.argv[4], 8) if len(sys.argv) > 4 else None
    put(host, local, remote, mode)
