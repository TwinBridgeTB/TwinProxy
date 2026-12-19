#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 .text 的规范 CRC32 写进 .tpck 节。

规范 CRC 的定义（必须与 bootstrap.cpp 的 CalcTextCRC 完全一致）：
  取 .text 虚拟内容（VirtualSize 字节，注意不是 SizeOfRawData），
  先把所有重定位条目覆盖的字节清零，再算标准 CRC32（zlib.crc32）。

这样做的原因：反射加载时 ReflectiveLoader 按 .reloc 改写 .text 里的
绝对地址，文件态是重定位前的值，内存态是重定位后的值。两边都把
这些字节当 0，才能算出同一个数。

.tpck 布局：
  [0] u32  魔数 0x5450434B ("KCPT")
  [1] u32  期望 CRC32
  [2] u32  .text 虚拟地址（RVA）
  [3] u32  .text 虚拟大小

用法：
  python patch_text_crc.py <dll>            写入
  python patch_text_crc.py <dll> --verify   只校验当前值是否与重算一致
  python patch_text_crc.py <dll> --simulate 模拟重定位后校验（验证算法正确性）
"""
import struct
import sys
import random
import zlib

MAGIC = 0x5450434B  # "KCPT"


def parse_sections(b):
    pe = struct.unpack_from('<I', b, 0x3C)[0]
    nsec = struct.unpack_from('<H', b, pe + 6)[0]
    opt = struct.unpack_from('<H', b, pe + 20)[0]
    so = pe + 24 + opt
    secs = {}
    for i in range(nsec):
        o = so + i * 40
        name = b[o:o + 8].rstrip(b'\0').decode('ascii', 'replace')
        vs, va, rs, ro = struct.unpack_from('<IIII', b, o + 8)
        secs[name] = dict(vs=vs, va=va, rs=rs, ro=ro, hdr=o)
    return pe, opt, so, nsec, secs


def text_bytes(b, text):
    """取 .text 的虚拟内容，长度 = VirtualSize。"""
    buf = bytearray(text['vs'])
    n = min(text['rs'], text['vs'])
    buf[0:n] = b[text['ro']:text['ro'] + n]
    return buf


def zero_relocs(b, rel, buf, text):
    """把落在 .text 内的重定位字节清零，返回清掉的字节数。"""
    text_va = text['va']
    text_end = text_va + text['vs']
    p = rel['ro']
    end = rel['ro'] + rel['rs']
    zeroed = 0
    while p + 8 <= end:
        va_blk, sz = struct.unpack_from('<II', b, p)
        if sz == 0:
            break
        n = (sz - 8) // 2
        for k in range(n):
            e = struct.unpack_from('<H', b, p + 8 + k * 2)[0]
            t = e >> 12
            w = 8 if t == 10 else (4 if t == 3 else 0)   # DIR64 / HIGHLOW
            if not w:
                continue
            off = va_blk + (e & 0x0FFF)
            for j in range(w):
                a = off + j
                if text_va <= a < text_end:
                    buf[a - text_va] = 0
                    zeroed += 1
        p += sz
    return zeroed


def compute(b, secs):
    text = secs['.text']
    rel = secs.get('.reloc')
    buf = text_bytes(b, text)
    zeroed = 0
    if rel and rel['rs']:
        zeroed = zero_relocs(b, rel, buf, text)
    return zlib.crc32(bytes(buf)) & 0xFFFFFFFF, zeroed


def simulate(b, secs, expect_crc, text_rva, text_size):
    """模拟 ReflectiveLoader：复制节区到内存、按任意 delta 重定位，
    再用同样的「清零重定位字节」算法算 CRC，验证与写入值一致。"""
    text = secs['.text']
    rel = secs['.reloc']
    delta = random.randint(0x10000, 0x7FFF0000)

    mem = bytearray(text_bytes(b, text))   # 只关心 .text 段

    # 模拟重定位：每个条目加上 delta（与 ReflectiveLoader 的 DIR64/HIGHLOW 一致）
    p = rel['ro']
    end = rel['ro'] + rel['rs']
    modified_in_text = 0
    while p + 8 <= end:
        va_blk, sz = struct.unpack_from('<II', b, p)
        if sz == 0:
            break
        n = (sz - 8) // 2
        for k in range(n):
            e = struct.unpack_from('<H', b, p + 8 + k * 2)[0]
            t = e >> 12
            if t != 10 and t != 3:
                continue
            off = va_blk + (e & 0x0FFF)
            if text['va'] <= off < text['va'] + text['vs'] - 8:
                # 只在 .text 内模拟改写（其余节不影响本段 CRC）
                if t == 10:
                    v = struct.unpack_from('<Q', mem, off - text['va'])[0]
                    struct.pack_into('<Q', mem, off - text['va'], (v + delta) & 0xFFFFFFFFFFFFFFFF)
                    modified_in_text += 1
        p += sz

    # 清零（注意：此时读的是被改写后的内存态，但清零的是同一批位置）
    buf = bytearray(mem)
    zeroed = zero_relocs(b, rel, buf, text)
    crc = zlib.crc32(bytes(buf)) & 0xFFFFFFFF

    print(f"  模拟 delta      = 0x{delta:X}")
    print(f"  .text 内被改写  = {modified_in_text} 处")
    print(f"  清零字节        = {zeroed}")
    print(f"  模拟内存态 CRC  = 0x{crc:08X}")
    print(f"  写入的期望 CRC  = 0x{expect_crc:08X}")
    ok = (crc == expect_crc)
    print(f"  结果            = {'一致 ✓ 算法正确' if ok else '不一致 ✗ 算法有误'}")
    return ok


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    path = sys.argv[1]
    mode = sys.argv[2] if len(sys.argv) > 2 else '--patch'

    b = bytearray(open(path, 'rb').read())
    pe, opt, so, nsec, secs = parse_sections(b)
    for need in ('.text', '.reloc', '.tpck'):
        if need not in secs:
            print(f"错误: 找不到节 {need}")
            return 1

    text = secs['.text']
    tpck = secs['.tpck']

    if mode == '--verify' or mode == '--simulate':
        magic, crc_stored, rva_stored, size_stored = struct.unpack_from('<IIII', b, tpck['ro'])
        print(f"文件: {path}")
        print(f"  .tpck 魔数   = 0x{magic:08X} ({'OK' if magic == MAGIC else '未写入'})")
        print(f"  存储 CRC     = 0x{crc_stored:08X}")
        print(f"  存储 RVA/Size= 0x{rva_stored:X} / {size_stored}")
        calc, zeroed = compute(b, secs)
        print(f"  重算 CRC     = 0x{calc:08X}  (清零字节 {zeroed})")
        print(f"  存储值匹配   = {'是 ✓' if calc == crc_stored else '否 ✗'}")
        if mode == '--simulate':
            return 0 if simulate(b, secs, crc_stored, rva_stored, size_stored) else 1
        return 0 if calc == crc_stored else 1

    # ---- patch ----
    crc, zeroed = compute(b, secs)
    struct.pack_into('<IIII', b, tpck['ro'], MAGIC, crc, text['va'], text['vs'])
    open(path, 'wb').write(b)
    print(f"已写入 {path}")
    print(f"  魔数        = 0x{MAGIC:08X}")
    print(f"  期望 CRC    = 0x{crc:08X}")
    print(f"  .text RVA   = 0x{text['va']:X}")
    print(f"  .text Size  = {text['vs']}")
    print(f"  清零字节    = {zeroed}")
    print("注意: 必须在签名/加壳之前执行，写入会改变文件字节。")
    return 0


if __name__ == '__main__':
    sys.exit(main())