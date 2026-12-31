#!/usr/bin/env bash
# 云电脑编译链接恢复脚本
# 根分区是 kata 容器快照层，重启就回滚，apt 装的东西全没。
# /home/user 才是持久卷，所以这个脚本本身能活下来，重开会话先跑它。
set -u

CXX=x86_64-w64-mingw32-g++-posix
WINDRES=x86_64-w64-mingw32-windres

ok() { command -v "$1" >/dev/null 2>&1; }

if ok "$CXX" && ok "$WINDRES"; then
    echo "[env] mingw 已在，直接编译"
    exit 0
fi

echo "[env] mingw 不在（快照层被回滚了），开始装"

# 阿里云源，archive.ubuntu.com 在这是 503
if ! grep -q aliyun /etc/apt/sources.list 2>/dev/null; then
    sudo sed -i 's|http://archive.ubuntu.com/ubuntu/|https://mirrors.aliyun.com/ubuntu/|g; s|http://security.ubuntu.com/ubuntu/|https://mirrors.aliyun.com/ubuntu/|g' /etc/apt/sources.list
fi

sudo apt-get update -qq
sudo apt-get install -y --no-install-recommends \
    g++-mingw-w64-x86-64 gcc-mingw-w64-x86-64 >/dev/null

if ok "$CXX"; then
    echo "[env] 装好了"
else
    echo "[env] 装失败，检查网络" >&2
    exit 1
fi
