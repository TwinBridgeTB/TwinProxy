# -*- coding: utf-8 -*-
"""TwinProxy 源码乱码检测（build_all.ps1 编译前自动执行）。
检测三类问题（只报高置信，避免误报项目故意的中文标点）：
1) 非法 UTF-8 字节序列（文件按 UTF-8 严格解码失败）
2) 替换符 U+FFFD
3) GBK/ANSI 误读 UTF-8 的典型高置信乱码字符：
   鈥 U+9215（UTF-8 破折号 0xE2 0x80 0x94 被 GBK 读成）、
   锟 U+951F（UTF-8 被 GBK 读的填充特征）
用法: python scan_mojibake.py [--root <dir>]
返回码：0 = 干净；1 = 发现乱码
"""
import os
import sys

# 高置信乱码字符（排除 ·→“” 等正常中文标点，避免误报）
HIGH_CONFIDENCE = set('\u9215\u951f\ufffd\u9216\u9523')

# 排除目录：构建产物、缓存、日志
SKIP_DIRS = {'build', '.build', '产物', 'logs', '_shots', 'tools', 'lib',
             '.git', 'node_modules', 'jdumps', 'backup', '_backup'}


def is_mojibake(line: str) -> bool:
    return any(ch in HIGH_CONFIDENCE for ch in line)


def scan(root: str):
    issues = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        for fn in filenames:
            if not fn.lower().endswith(('.cpp', '.h', '.hpp', '.c', '.java',
                                        '.ps1', '.html', '.json', '.rc')):
                continue
            # 跳过构建日志（build*.txt 是编译器输出，GBK 编码正常）
            if fn.lower().startswith('build') and fn.lower().endswith('.txt'):
                continue
            path = os.path.join(dirpath, fn)
            try:
                raw = open(path, 'rb').read()
            except OSError:
                continue
            try:
                text = raw.decode('utf-8')
            except UnicodeDecodeError as e:
                issues.append((path, 0, 'INVALID_UTF8: %s' % e))
                continue
            for i, line in enumerate(text.split('\n'), 1):
                if is_mojibake(line):
                    issues.append((path, i, line.rstrip('\r')[:120]))
    return issues


def main():
    # 默认扫仓库根，可用 --root= 覆盖
    root = os.environ.get('TWINPROXY_ROOT') or os.path.abspath(
        os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..'))
    for a in sys.argv:
        if a.startswith('--root='):
            root = a.split('=', 1)[1]
    issues = scan(root)
    if not issues:
        print('SCAN OK: no mojibake or invalid UTF-8 in source files')
        return 0
    print('SCAN FOUND %d issue(s):' % len(issues))
    for path, lineno, detail in issues:
        if lineno == 0:
            print('  [%s] %s' % (detail.split(':')[0], path))
        else:
            print('  %s:%d %r' % (path, lineno, detail))
    return 1


if __name__ == '__main__':
    sys.exit(main())
