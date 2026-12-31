#!/usr/bin/env bash
# TwinProxyMain MinGW-w64 交叉编译（Linux 云主机）
#
# 依赖：
#   sudo apt-get install -y --no-install-recommends g++-mingw-w64-x86-64-posix gcc-mingw-w64-x86-64-posix
#
# 产物：build-mingw/out/TwinProxy1.21.8.dll、build-mingw/out/TwinProxy.exe
#
# 说明：这只是逻辑验证版，不加固（无 UPX / 无 ASM 字符串加密 / 无签名 / 无 UAC 清单）。
# 交付版一律回本地 Windows 跑 scripts/build_all.ps1（MSVC + 完整加固）。
set -euo pipefail

cd "$(dirname "$0")/.."
BUILD=build-mingw
TOOLCHAIN=cmake/toolchain-mingw-x64.cmake

if ! command -v x86_64-w64-mingw32-g++ >/dev/null 2>&1; then
    echo "缺少 mingw-w64，先装："
    echo "  sudo apt-get install -y --no-install-recommends g++-mingw-w64-x86-64-posix gcc-mingw-w64-x86-64-posix"
    exit 1
fi

echo "==> 1/2 cmake 配置（$BUILD）"
cmake -S . -B "$BUILD" -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN"

echo "==> 2/2 编译（$(nproc) 核）"
cmake --build "$BUILD" -j"$(nproc)"

echo
echo "==> 产物"
ls -lh "$BUILD/out" 2>/dev/null || true
file "$BUILD/out"/*.dll "$BUILD/out"/*.exe 2>/dev/null || true
