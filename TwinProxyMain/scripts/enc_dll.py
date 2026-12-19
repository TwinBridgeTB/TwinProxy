# -*- coding: utf-8 -*-
# 把 DLL 加密成 dll_data.inc：不再落一张 256 字节 XOR 表，
# 只落 16 字节种子，运行期用 SplitMix64 流生成密钥字节。
# 生成算法必须与 injector/core/cli.cpp 的 ks_byte 完全一致。
import sys, os, secrets

MASK = (1 << 64) - 1
GOLD = 0x9E3779B97F4A7C15


def mix64(z):
    z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & MASK
    z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & MASK
    return (z ^ (z >> 31)) & MASK


def ks_byte(s0, s1, i):
    ctr = i >> 3
    v = mix64((s0 ^ ((ctr * GOLD) & MASK) ^ s1) & MASK)
    return (v >> ((i & 7) * 8)) & 0xFF


def main():
    if len(sys.argv) != 3:
        print("usage: enc_dll.py <dll> <out.inc>")
        return 2
    dll_path, out_path = sys.argv[1], sys.argv[2]
    raw = open(dll_path, "rb").read()
    if not raw:
        print("空文件: " + dll_path)
        return 1
    s0 = int.from_bytes(secrets.token_bytes(8), "little")
    s1 = int.from_bytes(secrets.token_bytes(8), "little")
    enc = bytes(b ^ ks_byte(s0, s1, i) for i, b in enumerate(raw))

    out = []
    out.append("// Auto-generated: embedded TwinProxy DLL (SplitMix64 keystream, seed below)")
    out.append("#pragma once")
    out.append("static const unsigned char dll_data[] = {")
    for i in range(0, len(enc), 64):
        out.append(", ".join("0x%02X" % b for b in enc[i:i + 64]) + ", ")
    out.append("};")
    out.append("static const unsigned long long dll_seed[2] = { 0x%016XULL, 0x%016XULL };" % (s0, s1))
    out.append("static const unsigned int dll_data_len = sizeof(dll_data);")
    open(out_path, "w", encoding="utf-8", newline="\n").write("\n".join(out) + "\n")
    print("dll=%d bytes -> %s" % (len(raw), out_path))
    return 0


if __name__ == "__main__":
    sys.exit(main())
