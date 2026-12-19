# -*- coding: utf-8 -*-
"""
rebuild_jni_strings.py — 把 JNI 包装调用里"漏掉的尾部字面量"并入同一张表。

背景：j.object/j.integer 这类包装是多字符串参数
      j.integer(obj, cls, "getLatency", "m_105330_", "()I")
初版只替换了前两组，第三个（签名）留成明文。
本脚本不按方法名匹配（j.make/j.get 是 policy 解析器，不能用），
而是以"该行已出现 JniS(" 为判据 —— 说明这是已经处理过的 JNI 调用点 ——
再把这一行里仍未加密的字面量全部并入表内。

单一真源：明文只保留在 jni_strings.h 的枚举注释里一份，
          jni_strings.cpp 只有密文。
"""
import ast
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JNI_DIR = os.path.join(ROOT, 'native', 'jni')
H_PATH = os.path.join(JNI_DIR, 'jni_strings.h')
CPP_PATH = os.path.join(JNI_DIR, 'jni_strings.cpp')

LIT_RE = re.compile(r'"(?:[^"\\\n]|\\.)*"')
ENUM_RE = re.compile(r'^\s*kJ_(\d{4}),\s*//\s*"(.*)"\s*$', re.M)
# 方法/字段描述符：()V (I)V (Ljava/util/UUID;...)V ()Lnet/...; 等
SIG_RE = re.compile(r'^\([^)]*\)(\[|L|V|Z|B|C|S|I|J|F|D)')


def decode_lit(py_src):
    """把字面量文本（含外层引号）还原为真实字符串。"""
    try:
        return ast.literal_eval(py_src)
    except Exception:
        return None


def parse_existing():
    """从 h 的注释反解 已有编号 -> 字面量文本（不含外层引号）。"""
    txt = open(H_PATH, 'r', encoding='utf-8').read()
    items = {}
    for m in ENUM_RE.finditer(txt):
        items[int(m.group(1))] = m.group(2)
    return items


def encrypt(idx, data):
    k0 = (0x9E3779B1 * (idx + 1)) & 0xFFFFFFFF
    out = []
    for i, b in enumerate(data):
        key = ((k0 >> ((i % 4) * 8)) & 0xFF) ^ ((i * 37) & 0xFF)
        out.append(b ^ key)
    return out


def inside_macro_call(masked_line, pos):
    """pos 处是否位于某个全大写宏调用（如 PACKET(...)）的括号内。
    masked_line 是把字面量内容替换为空格后的等长副本，避免串内括号干扰。"""
    depth = 0
    i = pos - 1
    while i >= 0:
        ch = masked_line[i]
        if ch == ')':
            depth += 1
        elif ch == '(':
            if depth == 0:
                j = i - 1
                while j >= 0 and (masked_line[j].isalnum() or masked_line[j] == '_'):
                    j -= 1
                name = masked_line[j + 1:i]
                if len(name) >= 3 and name[0].isalpha() and name.upper() == name:
                    return True
                return False
            depth -= 1
        i -= 1
    return False


def main():
    dry = '--dry-run' in sys.argv
    existing = parse_existing()
    table = dict(existing)                    # id -> inner text
    lookup = {}
    for i, t in existing.items():
        v = decode_lit('"' + t + '"')
        if v is not None:
            lookup[v] = i

    next_id = (max(existing) + 1) if existing else 0

    files = []
    for dirpath, _dirs, names in os.walk(os.path.join(ROOT, 'native')):
        for n in names:
            if n.endswith('.cpp'):
                files.append(os.path.join(dirpath, n))
    files.sort()

    changed = []
    added = 0

    for path in files:
        if os.path.abspath(path) == os.path.abspath(CPP_PATH):
            continue
        src = open(path, 'r', encoding='utf-8').read()
        lines = src.split('\n')
        touched = False

        for li, line in enumerate(lines):
            # 触发条件：本行已出现 JniS(、或含 JNI 描述符字面量
            # （后者用于 j.object/j.integer 这类多串包装，它们不在 CALL_RE 里）、
            # 或含 LogAndClearException（148 处的异常上下文标签，同为明文暴露面）
            trig = ('JniS(' in line) or ('LogAndClearException(' in line)
            if not trig:
                for mm in LIT_RE.finditer(line):
                    vv = decode_lit(mm.group(0))
                    if vv is not None and SIG_RE.match(vv):
                        trig = True
                        break
            if not trig:
                continue
            new_parts = []
            last = 0
            hit = False
            masked = LIT_RE.sub(lambda mm: '"' + ' ' * (len(mm.group(0)) - 2) + '"', line)
            for m in LIT_RE.finditer(line):
                # 已经被 JniS(kJ_n) 直接包裹的跳过（只认紧邻，不能用窗口）
                if re.search(r'JniS\(kJ_\d{4}\)$', line[:m.start()]):
                    continue
                # 拼接宏（PACKET("...") 之类）的参数必须保持字面量
                if inside_macro_call(masked, m.start()):
                    continue
                text = m.group(0)
                val = decode_lit(text)
                if val is None:
                    continue
                if val in lookup:
                    kid = lookup[val]
                else:
                    kid = next_id
                    next_id += 1
                    table[kid] = text[1:-1]
                    lookup[val] = kid
                    added += 1
                new_parts.append((m.start(), m.end(), 'JniS(kJ_%04d)' % kid))
                hit = True
            if not hit:
                continue
            buf = []
            for s, e, rep in new_parts:
                buf.append(line[last:s])
                buf.append(rep)
                last = e
            buf.append(line[last:])
            lines[li] = ''.join(buf)
            touched = True

        if touched:
            new_src = '\n'.join(lines)
            if not dry:
                open(path, 'w', encoding='utf-8', newline='').write(new_src)
            changed.append(os.path.relpath(path, ROOT))

    print('已有条目: %d' % len(existing))
    print('新增条目: %d' % added)
    print('最终条目: %d' % len(table))
    print('改写文件: %d' % len(changed))
    for c in changed:
        print('  ' + c)

    if dry:
        print('[dry-run] 未写盘')
        return

    # 重新生成 h
    order = sorted(table)
    h = []
    h.append('// ====================================================================')
    h.append('//  jni_strings.h — JNI 方法名 / 签名 单一真源（自动生成，勿手改）')
    h.append('//  由 scripts/gen_jni_strings.py + rebuild_jni_strings.py 收集去重而来。')
    h.append('//  约定：全项目同一字符串只在 jni_strings.cpp 里存一份，且以密文落盘；')
    h.append('//        这里只给出 id 枚举，注释标出对应的明文供查阅。')
    h.append('// ====================================================================')
    h.append('#pragma once')
    h.append('')
    h.append('enum JniStrId : int {')
    for i in order:
        h.append('    kJ_%04d,   // "%s"' % (i, table[i]))
    h.append('    kJ_COUNT')
    h.append('};')
    h.append('')
    h.append('// 取第 id 条明文字符串（首次调用时解密并常驻）。')
    h.append('const char* JniS(int id);')
    h.append('')
    open(H_PATH, 'w', encoding='utf-8', newline='').write('\n'.join(h))

    # 重新生成 cpp
    c = []
    c.append('// ====================================================================')
    c.append('//  jni_strings.cpp — JNI 字符串密文表与解密（自动生成，勿手改）')
    c.append('//')
    c.append('//  明文不在此出现两次：唯一一份是可读注释（在 jni_strings.h 的枚举里），')
    c.append('//  这里只有密文。加密用与日志文案表相同的 KeyAt 派生：')
    c.append('//      k0 = 0x9E3779B1 * (idx+1)，第 i 字节 key = (k0>>((i%4)*8)) ^ (i*37)')
    c.append('//')
    c.append('//  解密结果按 id 各自常驻一份（static char kStore[][256]），首次访问解开后')
    c.append('//  长期复用。不用 thread_local：本 DLL 反射加载注入，TLS 回调不执行。')
    c.append('// ====================================================================')
    c.append('#include "jni_strings.h"')
    c.append('')
    c.append('namespace {')
    c.append('')
    c.append('struct Blob { const unsigned char* p; unsigned short len; };')
    c.append('')
    c.append('inline unsigned char KeyAt(unsigned idx, unsigned i) {')
    c.append('    unsigned k0 = 0x9E3779B1u * (idx + 1u);')
    c.append('    return static_cast<unsigned char>(((k0 >> ((i % 4) * 8)) & 0xFFu) ^ ((i * 37u) & 0xFFu));')
    c.append('}')
    c.append('')
    for i in order:
        val = decode_lit('"' + table[i] + '"') or ''
        data = val.encode('utf-8')
        enc = encrypt(i, data)
        c.append('const unsigned char kE%d[] = {%s};' % (i, ','.join('0x%02X' % b for b in enc)))
    c.append('')
    c.append('const Blob kBlobs[kJ_COUNT] = {')
    for i in order:
        c.append('    {kE%d, sizeof(kE%d)},' % (i, i))
    c.append('};')
    c.append('')
    c.append('char kStore[kJ_COUNT][256];')
    c.append('unsigned char kInit[kJ_COUNT] = {0};')
    c.append('')
    c.append('}  // namespace')
    c.append('')
    c.append('const char* JniS(int id) {')
    c.append('    if (id < 0 || id >= kJ_COUNT) return "";')
    c.append('    if (!kInit[id]) {')
    c.append('        unsigned n = kBlobs[id].len;')
    c.append('        if (n > 255) n = 255;')
    c.append('        for (unsigned i = 0; i < n; ++i)')
    c.append('            kStore[id][i] = static_cast<char>(kBlobs[id].p[i] ^ KeyAt(static_cast<unsigned>(id), i));')
    c.append('        kStore[id][n] = 0;')
    c.append('        kInit[id] = 1;')
    c.append('    }')
    c.append('    return kStore[id];')
    c.append('}')
    c.append('')
    open(CPP_PATH, 'w', encoding='utf-8', newline='').write('\n'.join(c))

    print('已写出: %s' % H_PATH)
    print('已写出: %s' % CPP_PATH)


if __name__ == '__main__':
    main()