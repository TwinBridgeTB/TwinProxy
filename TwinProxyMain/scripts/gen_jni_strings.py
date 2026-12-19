#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
gen_jni_strings.py — JNI 方法名/签名单一真源化 + 编译期加密

做三件事：
  1) 扫描 native/**/*.cpp，收集 GetMethodID / GetStaticMethodID /
     GetFieldID / GetStaticFieldID 调用的前两个字面量（name、sig）；
  2) 去重后生成 native/jni/jni_strings.h + jni_strings.cpp：
     同一个字符串全项目只存一份，以密文落盘，运行时解密到每条一份的
     常驻存储（.bss，不用 thread_local —— 本 DLL 是反射加载注入的）；
  3) 就地改写调用点，把 "name" / "sig" 换成 JniS(kJ_xxxx)。

幂等：改写过的行不再含字面量，重复运行不会二次改动。

用法：
    python scripts/gen_jni_strings.py            # 生成 + 改写
    python scripts/gen_jni_strings.py --dry-run  # 只统计，不写任何文件
"""

import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
NATIVE = os.path.join(ROOT, 'native')
JNI_DIR = os.path.join(NATIVE, 'jni')
H_PATH = os.path.join(JNI_DIR, 'jni_strings.h')
CPP_PATH = os.path.join(JNI_DIR, 'jni_strings.cpp')
SELF = os.path.abspath(CPP_PATH)

# Mid / Sid 是 dump.cpp 里的包装（失败时清 pending exception）；
# ClassBuilder 的 addCodedMethod / addNativeMethod / methodRef 与 JNI 同形，
# 参数都是 (…, name, desc, …)。这几类必须一起处理，否则字面量仍留在产物里。
CALL_RE = re.compile(
    r'\b(GetMethodID|GetStaticMethodID|GetFieldID|GetStaticFieldID|Mid|Sid'
    r'|addCodedMethod|addNativeMethod|methodRef)\s*\(')
LIT_RE = re.compile(r'"((?:[^"\\]|\\.)*)"')

# 不经过函数调用的两类：常量式声明、const_cast 包装
CONST_DEF_RE = re.compile(
    r'constexpr\s+const\s+char\s*\*\s*(\w+)\s*=\s*((?:"(?:[^"\\]|\\.)*"\s*)+);')
CAST_RE = re.compile(r'const_cast<\s*char\s*\*>\s*\(\s*"((?:[^"\\]|\\.)*)"\s*\)')

KEY_MUL = 0x9E3779B1


def key_at(idx, i):
    k0 = (KEY_MUL * (idx + 1)) & 0xFFFFFFFF
    return ((k0 >> ((i % 4) * 8)) & 0xFF) ^ ((i * 37) & 0xFF)


def c_unescape(lit):
    out = bytearray()
    i, n = 0, len(lit)
    while i < n:
        c = lit[i]
        if c == '\\' and i + 1 < n:
            e = lit[i + 1]
            if e == 'n':
                out.append(10); i += 2
            elif e == 't':
                out.append(9); i += 2
            elif e == 'r':
                out.append(13); i += 2
            elif e == '\\':
                out.append(92); i += 2
            elif e == '"':
                out.append(34); i += 2
            elif e == 'x':
                out.append(int(lit[i + 2:i + 4], 16)); i += 4
            else:
                out += e.encode('utf-8'); i += 2
        else:
            out += c.encode('utf-8')
            i += 1
    return bytes(out)


def fmt_bytes(b):
    return ','.join('0x%02X' % x for x in b)


def find_call_spans(text):
    """
    返回每个 JNI 调用的参数区间 [start, end)。

    必须做括号匹配而不是按行找：dump.cpp 里有
        Mid(env, rlCls, "location",
            "()Lnet/minecraft/resources/ResourceLocation;")
    这种跨行写法。并且签名本身含括号（"(I)V"），所以扫描时要跳过字符串内容。
    """
    spans = []
    for m in CALL_RE.finditer(text):
        j = m.end() - 1          # 指向 '('
        depth = 0
        in_str = False
        while j < len(text):
            c = text[j]
            if in_str:
                if c == '\\':
                    j += 2
                    continue
                if c == '"':
                    in_str = False
            else:
                if c == '"':
                    in_str = True
                elif c == '(':
                    depth += 1
                elif c == ')':
                    depth -= 1
                    if depth == 0:
                        break
            j += 1
        spans.append((m.end(), j))
    return spans


def string_groups(seg):
    """
    把"相邻字面量"合并成一组，返回 [(start, end, joined_literal_body), ...]。

    必须这么做：原代码里长签名常被拆成两段相邻字面量交给编译器拼接，例如
        env->GetMethodID(cls, "(Lio/netty/...)",
                         "Lnet/minecraft/...;)V");
    若按单个字面量替换，只会换掉第一段，第二段留在原地变成语法错误。
    合并规则：两个字面量之间只隔空白（含换行）即视为同一组。
    """
    lits = list(LIT_RE.finditer(seg))
    groups = []
    for m in lits:
        if groups and seg[groups[-1][1]:m.start()].strip() == '':
            s0, _e0, body = groups[-1]
            groups[-1] = (s0, m.end(), body + m.group(1))
        else:
            groups.append((m.start(), m.end(), m.group(1)))
    return groups


def load_existing():
    """
    从已有 jni_strings.h 恢复编号，保证重复运行时 id 不漂移。
    没有它的话，第二次运行从零编号，已改写文件里写死的 kJ_xxxx 会全部指错。
    """
    order = []
    index = {}
    if not os.path.isfile(H_PATH):
        return order, index
    with open(H_PATH, 'r', encoding='utf-8', newline='') as f:
        text = f.read()
    for m in re.finditer(r'kJ_(\d+),\s*//\s*"(.*)"', text):
        n = int(m.group(1))
        while len(order) <= n:
            order.append(None)
        order[n] = m.group(2)
    for i, s in enumerate(order):
        if s is not None:
            index[s] = i
    return order, index


def collect():
    """返回 (order, index, edited)。order 按文件顺序+出现顺序排列。"""
    order, index = load_existing()

    def register(s):
        if s not in index:
            index[s] = len(order)
            order.append(s)
        return index[s]

    cpp_files = []
    hdr_files = []
    for dirpath, _, names in os.walk(NATIVE):
        for fn in names:
            p = os.path.join(dirpath, fn)
            if os.path.abspath(p) in (SELF, os.path.abspath(H_PATH)):
                continue
            if fn == 'jni.h':          # JNI 规范头，函数指针声明，不是调用
                continue
            if fn.endswith('.cpp'):
                cpp_files.append(p)
            elif fn.endswith('.h'):
                hdr_files.append(p)
    cpp_files.sort()
    hdr_files.sort()

    texts = {}
    edits = {}      # p -> [(start, end, kind, name, literal)]

    for p in cpp_files:
        with open(p, 'r', encoding='utf-8', newline='') as f:
            text = f.read()
        texts[p] = text
        lst = []
        for (s, e) in find_call_spans(text):
            groups = string_groups(text[s:e])
            if len(groups) < 2:     # 只有一个字面量说明 name/desc 是从变量传的
                continue
            for (a, b, body) in groups[:2]:     # 固定取 (name, desc)
                lst.append((s + a, s + b, 'call', '', body))
        for m in CAST_RE.finditer(text):
            lst.append((m.start(), m.end(), 'cast', '', m.group(1)))
        if lst:
            edits[p] = lst

    # 常量式声明（internal.h 里 4 条、relay_handler.cpp 里 3 条）也要扫头文件
    for p in hdr_files + cpp_files:
        if p not in texts:
            with open(p, 'r', encoding='utf-8', newline='') as f:
                texts[p] = f.read()
        text = texts[p]
        lst = edits.get(p, [])
        for m in CONST_DEF_RE.finditer(text):
            body = ''.join(x.group(1) for x in LIT_RE.finditer(m.group(2)))
            lst.append((m.start(), m.end(), 'define', m.group(1), body))
        if lst:
            edits[p] = lst

    # 第一遍：统一登记，先编号再替换
    for p, lst in edits.items():
        for e in lst:
            register(e[-1])

    # 第二遍：从后往前替换，避免偏移失效
    edited = {}
    for p, lst in edits.items():
        text = texts[p]
        for (a, b, kind, name, lit) in sorted(lst, key=lambda x: -x[0]):
            if kind == 'call':
                rep = 'JniS(kJ_%04d)' % index[lit]
            elif kind == 'cast':
                rep = 'const_cast<char*>(JniS(kJ_%04d))' % index[lit]
            else:
                # constexpr 不能调函数，改成宏：使用处写法不变，运行期求值
                rep = '#define %s (JniS(kJ_%04d))' % (name, index[lit])
            text = text[:a] + rep + text[b:]
        edited[p] = text
    return order, index, edited


def emit_header(order):
    L = []
    L.append('// ====================================================================')
    L.append('//  jni_strings.h — JNI 方法名 / 签名 单一真源（自动生成，勿手改）')
    L.append('//  由 scripts/gen_jni_strings.py 从各 .cpp 的 JNI 调用点收集去重而来。')
    L.append('//  约定：全项目同一字符串只在 jni_strings.cpp 里存一份，且以密文落盘；')
    L.append('//        这里只给出 id 枚举，注释标出对应的明文供查阅。')
    L.append('// ====================================================================')
    L.append('#pragma once')
    L.append('')
    L.append('enum JniStrId : int {')
    for i, s in enumerate(order):
        show = s.replace('*/', '* /')
        L.append('    kJ_%04d,   // "%s"' % (i, show))
    L.append('    kJ_COUNT')
    L.append('};')
    L.append('')
    L.append('// 取字符串指针。首次调用解密并常驻，之后直接返回。越界返回空串。')
    L.append('const char* JniS(int id);')
    L.append('')
    with open(H_PATH, 'w', encoding='utf-8', newline='') as f:
        f.write('\r\n'.join(L))


def emit_impl(order):
    L = []
    L.append('// ====================================================================')
    L.append('//  jni_strings.cpp — JNI 字符串密文表与解密（自动生成，勿手改）')
    L.append('//')
    L.append('//  明文不在此出现两次：唯一一份是可读注释（在 jni_strings.h 的枚举里），')
    L.append('//  这里只有密文。加密用与日志文案表相同的 KeyAt 派生：')
    L.append('//      k0 = 0x9E3779B1 * (idx+1)，第 i 字节 key = (k0>>((i%4)*8)) ^ (i*37)')
    L.append('//')
    L.append('//  解密结果按 id 各自常驻一份（static char kStore[][256]），首次访问解开后')
    L.append('//  长期复用。不用 thread_local：本 DLL 反射加载注入，TLS 回调不执行。')
    L.append('// ====================================================================')
    L.append('#include "jni_strings.h"')
    L.append('')
    L.append('namespace {')
    L.append('')
    L.append('struct Blob { const unsigned char* p; unsigned short len; };')
    L.append('')
    L.append('inline unsigned char KeyAt(unsigned idx, unsigned i) {')
    L.append('    unsigned k0 = 0x9E3779B1u * (idx + 1u);')
    L.append('    return static_cast<unsigned char>(((k0 >> ((i % 4) * 8)) & 0xFFu) ^ ((i * 37u) & 0xFFu));')
    L.append('}')
    L.append('')
    for i, s in enumerate(order):
        raw = c_unescape(s)
        enc = bytes(c ^ key_at(i, k) for k, c in enumerate(raw))
        if bytes(c ^ key_at(i, k) for k, c in enumerate(enc)) != raw:
            raise SystemExit('自校验失败 idx=%d' % i)
        L.append('const unsigned char kE%d[] = {%s};' % (i, fmt_bytes(enc)))
    L.append('')
    L.append('const Blob kTbl[kJ_COUNT] = {')
    for i, s in enumerate(order):
        L.append('    { kE%d, %d },' % (i, len(c_unescape(s))))
    L.append('};')
    L.append('')
    L.append('char kStore[kJ_COUNT][256];')
    L.append('')
    L.append('} // namespace')
    L.append('')
    L.append('const char* JniS(int id) {')
    L.append('    if (id < 0 || id >= kJ_COUNT) return "";')
    L.append('    if (kStore[id][0] == \'\\0\') {')
    L.append('        const Blob& e = kTbl[id];')
    L.append('        if (!e.p || e.len + 1u > 256u) return "";')
    L.append('        for (unsigned i = 0; i < e.len; ++i)')
    L.append('            kStore[id][i] = static_cast<char>(e.p[i] ^ KeyAt(static_cast<unsigned>(id), i));')
    L.append('        kStore[id][e.len] = \'\\0\';')
    L.append('    }')
    L.append('    return kStore[id];')
    L.append('}')
    L.append('')
    with open(CPP_PATH, 'w', encoding='utf-8', newline='') as f:
        f.write('\r\n'.join(L))


def add_include_text(path, text):
    """在第一个 #include 之后插入 jni_strings.h（相对路径按目录深度自动算）。"""
    depth = os.path.relpath(JNI_DIR, os.path.dirname(path)).replace('\\', '/')
    inc = '#include "%s/jni_strings.h"' % depth
    if inc in text:
        return text
    idx = text.find('#include')
    if idx < 0:
        return inc + '\n' + text
    end = text.find('\n', idx)
    if end < 0:
        return text + '\n' + inc
    return text[:end + 1] + inc + '\n' + text[end + 1:]


def main():
    dry = '--dry-run' in sys.argv
    order, index, edited = collect()
    if not order:
        print('没有发现需要处理的 JNI 调用点（可能已经全部改写过了）')
        return

    print('唯一字符串: %d' % len(order))
    print('涉及文件: %d' % len(edited))
    total_lits = sum(1 for _ in range(0))  # 占位，下面单独统计
    if dry:
        for p in sorted(edited):
            print('  %s' % os.path.relpath(p, ROOT))
        return

    if not os.path.isdir(JNI_DIR):
        os.makedirs(JNI_DIR)

    emit_header(order)
    emit_impl(order)

    for p, text in edited.items():
        text = add_include_text(p, text)
        with open(p, 'w', encoding='utf-8', newline='') as f:
            f.write(text)

    print('已生成: %s' % H_PATH)
    print('已生成: %s' % CPP_PATH)
    print('已改写:')
    for p in sorted(edited):
        print('  %s' % os.path.relpath(p, ROOT))


if __name__ == '__main__':
    main()