#pragma once
// anti_debug.h , 运行时反调试（v1.2.2.8）
#include <windows.h>

namespace antidebug {

namespace detail {

// 只取 PEB 前 3 字节，避免引入 winternl.h 的完整结构定义（不同 SDK 版本字段有差异）
struct PebPrefix {
    BYTE reserved0;
    BYTE reserved1;
    BYTE beingDebugged;
};

inline bool pebFlag() {
#ifdef _WIN64
    auto peb = reinterpret_cast<PebPrefix*>(__readgsqword(0x60));
#else
    auto peb = reinterpret_cast<PebPrefix*>(__readfsdword(0x30));
#endif
    return peb != nullptr && peb->beingDebugged != 0;
}

} // namespace detail

inline bool detected() {
    if (IsDebuggerPresent()) return true;

    BOOL remote = FALSE;
    if (CheckRemoteDebuggerPresent(GetCurrentProcess(), &remote) && remote) return true;

    if (detail::pebFlag()) return true;

    return false;
}

inline void enforce() {
    if (!detected()) return;

    // 二次确认：瞬时扫描放行，持续调试才处理
    Sleep(80);
    if (!detected()) return;

    ExitProcess(0);
}

} // namespace antidebug
