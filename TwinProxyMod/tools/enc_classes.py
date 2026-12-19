# -*- coding: utf-8 -*-
# 把指定 class 从 jar 里取出来加密成 tpx/<类名>.bin，再删掉原 class。
# 密钥种子从 EncLoader.java 的 SEED 常量读，保证只有一处真源。
# 用法: python enc_classes.py <jar> <全限定类名1> [类名2 ...]
import sys, os, re, io, zipfile

GOLD = 0x9E3779B97F4A7C15
MASK = (1 << 64) - 1


def mix64(z):
    z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & MASK
    z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & MASK
    return (z ^ (z >> 31)) & MASK


def ks_byte(s0, s1, i):
    ctr = i >> 3
    v = mix64((s0 ^ ((ctr * GOLD) & MASK) ^ s1) & MASK)
    return (v >> ((i & 7) * 8)) & 0xFF


def read_seed():
    here = os.path.dirname(os.path.abspath(__file__))
    src = os.path.join(here, "..", "Src", "Common", "com", "twinproxypatch", "EncLoader.java")
    text = open(src, encoding="utf-8").read()
    m = re.search(r'SEED\s*=\s*"([0-9a-fA-F]{1,16}):([0-9a-fA-F]{1,16})"', text)
    if not m:
        raise SystemExit("EncLoader.java 里找不到 SEED 常量")
    return int(m.group(1), 16), int(m.group(2), 16)


def main():
    if len(sys.argv) < 3:
        print("usage: enc_classes.py <jar> <class...>")
        return 2
    jar = sys.argv[1]
    names = sys.argv[2:]
    s0, s1 = read_seed()

    zin = zipfile.ZipFile(jar, "r")
    items = [(i, zin.read(i.filename)) for i in zin.infolist()]
    zin.close()

    have = set(i.filename for i, _ in items)
    if "com/twinproxypatch/EncLoader.class" not in have:
        print("WARN: jar 内没有 EncLoader.class，加密类将无法自解")
    if not any(n.startswith("com/twinproxypatch/TranslationC") for n in have):
        print("WARN: 没找到实现类，可能被 ProGuard 改名/裁掉了")

    out = []
    enc_count = 0
    for info, data in items:
        target = None
        for n in names:
            if info.filename == n.replace(".", "/") + ".class":
                target = n
                break
        if target is None:
            out.append((info, data))
            continue
        enc = bytes(b ^ ks_byte(s0, s1, i) for i, b in enumerate(data))
        bin_name = "tpx/" + target + ".bin"
        zi = zipfile.ZipInfo(bin_name, date_time=info.date_time)
        zi.compress_type = zipfile.ZIP_DEFLATED
        out.append((zi, enc))
        enc_count += 1

    if enc_count != len(names):
        print("WARN: 期望加密 %d 个，实际 %d 个" % (len(names), enc_count))

    tmp = jar + ".tmp"
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as zout:
        for info, data in out:
            zout.writestr(info, data)
    os.replace(tmp, jar)
    print("加密完成: %d 个类 -> %s" % (enc_count, os.path.basename(jar)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
