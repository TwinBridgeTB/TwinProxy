#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
enc_log_texts.py — 日志文案表编译期加密

把 native/logging/log_texts.cpp 里的两张文案表
（kTexts 英文 / kTextsZh 中文）加密成密文字节数组，生成
native/logging/log_texts_enc.inc，供同一文件的 #if 分支编译使用。

设计要点：
  * 明文表仍留在 log_texts.cpp 里（人可读、脚本可解析），但被
    #if defined(TP_USE_ENCRYPTED_TEXTS) 的分支排除，不会进入二进制。
  * 密文表运行时由 TextOf / TextOfZh 解密到 thread_local 缓冲，
    英文/中文各一条，互不覆盖（LogText 双语模式会同时取两条）。
  * 每条用不同密钥种子（表下标参与派生），单字节 XOR 工具扫不出规律。

用法：
    python scripts/enc_log_texts.py           # 生成 .inc
    python scripts/enc_log_texts.py --check   # 只校验现有 .inc 是否能解回原文
"""

import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CPP  = os.path.join(ROOT, 'native', 'logging', 'log_texts.cpp')
HDR  = os.path.join(ROOT, 'native', 'logging', 'log_texts.h')
OUT  = os.path.join(ROOT, 'native', 'logging', 'log_texts_enc.inc')

# 形如：/* LT_XXX_01 */ "文案"
ITEM_RE = re.compile(r'/\*\s*(LT_[A-Z0-9_]+)\s*\*/\s*("(?:[^"\\]|\\.)*")?', re.S)


def c_unescape(lit):
    """把 C 字符串字面量（含引号）还原成 bytes，正确处理转义与 UTF-8 中文。"""
    s = lit[1:-1]
    out = bytearray()
    i = 0
    n = len(s)
    while i < n:
        c = s[i]
        if c == '\\' and i + 1 < n:
            e = s[i + 1]
            if e == 'n':
                out.append(10); i += 2
            elif e == 't':
                out.append(9); i += 2
            elif e == 'r':
                out.append(13); i += 2
            elif e == '0':
                out.append(0); i += 2
            elif e == '\\':
                out.append(92); i += 2
            elif e == '"':
                out.append(34); i += 2
            elif e == "'":
                out.append(39); i += 2
            elif e == 'x':
                out.append(int(s[i + 2:i + 4], 16)); i += 4
            else:
                out += e.encode('utf-8'); i += 2
        else:
            out += c.encode('utf-8')
            i += 1
    return bytes(out)


def key_at(idx, i):
    """与 C++ 端 KeyAt 完全一致的密钥派生。"""
    k0 = (0x9E3779B1 * (idx + 1)) & 0xFFFFFFFF
    return ((k0 >> ((i % 4) * 8)) & 0xFF) ^ ((i * 37) & 0xFF)


def crypt(data, idx):
    return bytes(b ^ key_at(idx, i) for i, b in enumerate(data))


def read_lt_count():
    with open(HDR, 'r', encoding='utf-8-sig') as f:
        txt = f.read()
    m = re.search(r'LT_COUNT\s*=\s*(\d+)', txt)
    if not m:
        raise SystemExit('无法在 log_texts.h 找到 LT_COUNT')
    return int(m.group(1))


def extract(text, table_name):
    """提取一张表的全部条目，返回 [(label, literal_or_None), ...]。"""
    key = table_name + '[LT_COUNT] = {'
    i = text.index(key)
    j = text.index('};', i)
    block = text[i:j]
    items = []
    for m in ITEM_RE.finditer(block):
        items.append((m.group(1), m.group(2)))
    return items


def fmt_bytes(b):
    return ','.join('0x%02X' % x for x in b)


def generate():
    lt_count = read_lt_count()
    with open(CPP, 'r', encoding='utf-8') as f:
        text = f.read()

    en = extract(text, 'kTexts')
    zh = extract(text, 'kTextsZh')

    if len(en) != lt_count:
        raise SystemExit('英文表条目数 %d 与 LT_COUNT %d 不符' % (len(en), lt_count))
    if len(zh) != lt_count:
        raise SystemExit('中文表条目数 %d 与 LT_COUNT %d 不符' % (len(zh), lt_count))

    lines = []
    lines.append('// ====================================================================')
    lines.append('//  log_texts_enc.inc — 自动生成，勿手改')
    lines.append('//  由 scripts/enc_log_texts.py 从 log_texts.cpp 的 kTexts / kTextsZh 生成')
    lines.append('//  在 namespace logtext 内被 include，依赖 EncBlob 与 KeyAt')
    lines.append('// ====================================================================')
    lines.append('')

    # 密文字节数组
    stats = []
    for tag, items in (('En', en), ('Zh', zh)):
        for idx, (label, lit) in enumerate(items):
            if lit is None:
                continue
            raw = c_unescape(lit)
            enc = crypt(raw, idx)
            if crypt(enc, idx) != raw:
                raise SystemExit('自校验失败：%s idx=%d' % (tag, idx))
            lines.append('static const unsigned char kEnc%s_%d[] = {%s};'
                         % (tag, idx, fmt_bytes(enc)))
        lines.append('')

    # 索引表
    for tag, items in (('En', en), ('Zh', zh)):
        arr = 'kTextsEnc' if tag == 'En' else 'kTextsZhEnc'
        lines.append('static const EncBlob %s[LT_COUNT] = {' % arr)
        for idx, (label, lit) in enumerate(items):
            if lit is None:
                lines.append('    /* %-32s */ { nullptr, 0 },' % label)
            else:
                ln = len(c_unescape(lit))
                lines.append('    /* %-32s */ { kEnc%s_%d, %d },' % (label, tag, idx, ln))
        lines.append('};')
        lines.append('')

    body = '\r\n'.join(lines)
    with open(OUT, 'w', encoding='utf-8', newline='') as f:
        f.write(body)

    total = 0
    maxlen = 0
    for items in (en, zh):
        for _, lit in items:
            if lit is not None:
                L = len(c_unescape(lit))
                total += L
                maxlen = max(maxlen, L)
    print('生成完成: %s' % OUT)
    print('  条目: 英文 %d / 中文 %d（LT_COUNT=%d）' % (len(en), len(zh), lt_count))
    print('  明文字节合计: %d，最长单条: %d 字节' % (total, maxlen))
    print('  空条目: 英文 %d / 中文 %d'
          % (sum(1 for _, l in en if l is None), sum(1 for _, l in zh if l is None)))


def check():
    """校验已生成的 .inc 能解回与源码完全一致的内容。"""
    lt_count = read_lt_count()
    with open(CPP, 'r', encoding='utf-8') as f:
        text = f.read()
    en = extract(text, 'kTexts')
    zh = extract(text, 'kTextsZh')
    with open(OUT, 'r', encoding='utf-8') as f:
        inc = f.read()

    ok = 0
    bad = []
    for tag, items in (('En', en), ('Zh', zh)):
        for idx, (label, lit) in enumerate(items):
            if lit is None:
                continue
            raw = c_unescape(lit)
            enc = crypt(raw, idx)
            hexs = fmt_bytes(enc)
            if hexs in inc:
                ok += 1
            else:
                bad.append('%s_%d(%s)' % (tag, idx, label))
    print('校验: 命中 %d 条，缺失 %d 条' % (ok, len(bad)))
    if bad:
        print('  缺失: ' + ', '.join(bad[:20]))
        return 1
    return 0


if __name__ == '__main__':
    if '--check' in sys.argv:
        sys.exit(check())
    generate()