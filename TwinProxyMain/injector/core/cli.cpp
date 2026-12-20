// injector1.21.8.exe - one-file injector for the MinecraftProxy DLL (GUI).
#include <winsock2.h>
#include <windows.h>
#include <shellapi.h>
#include <iphlpapi.h>
#include <tlhelp32.h>
#include <stdio.h>
#include <string.h>
#include <wchar.h>
#include <vector>
#include <cstdint>
#include "RoamingPath.h"   // v1.1.2.0: 真实用户 Roaming（不受登录器重定向 APPDATA 影响）
#include "str_crypt.h"     // v1.2.2.2: 编译期字符串加密（TPS）

// Embedded MinecraftProxy1.21.8.dll payload (keystream-encrypted at rest;
// decrypted lazily on first use - regenerated whenever the DLL changes, see the
// header comment in dll_data.inc).
#include "dll_data.inc"


// v1.2.9.2: 不再落 256 字节密钥表，改用 16 字节种子 + SplitMix64 流。
// 与 scripts/enc_dll.py 的 ks_byte 必须逐字节一致，改一边必须改另一边。
static inline unsigned long long tp_mix64(unsigned long long z) {
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
    return z ^ (z >> 31);
}

static inline unsigned char tp_ks_byte(size_t i) {
    unsigned long long ctr = (unsigned long long)(i >> 3);
    unsigned long long v = tp_mix64(dll_seed[0] ^ (ctr * 0x9E3779B97F4A7C15ULL) ^ dll_seed[1]);
    return (unsigned char)(v >> ((i & 7) * 8));
}

static std::vector<uint8_t> s_dll_plain;
static const uint8_t* dll_plain(void) {
    if (s_dll_plain.empty() && dll_data_len > 0) {
        s_dll_plain.resize(dll_data_len);
        for (size_t i = 0; i < dll_data_len; ++i)
            s_dll_plain[i] = (uint8_t)(dll_data[i] ^ tp_ks_byte(i));
    }
    return s_dll_plain.empty() ? NULL : s_dll_plain.data();
}

// v1.0.8.2: 从 EXE 所在目录逐级向上找包含 TwinProxyMain 的目录作为项目根。
BOOL FindProjectRoot(char* out, int cap) {
    char exe[MAX_PATH];
    if (GetModuleFileNameA(NULL, exe, MAX_PATH) == 0 || GetLastError() == ERROR_INSUFFICIENT_BUFFER)
        return FALSE;
    char* s = strrchr(exe, '\\');
    if (!s) return FALSE;
    *s = 0;  // exe 所在目录

    char root[MAX_PATH];
    lstrcpynA(root, exe, MAX_PATH);
    char* p = root;
    BOOL found = FALSE;
    while (*p) {
        char probe[MAX_PATH];
        // v1.1.9.2: wsprintfA 不校验长度；p 最长可到 MAX_PATH，再拼 14 字节会写穿 probe
        snprintf(probe, sizeof(probe), "%s\\TwinProxyMain", p);
        DWORD attr = GetFileAttributesA(probe);
        if (attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_DIRECTORY)) {
            found = TRUE;
            break;
        }
        char* q = strrchr(p, '\\');
        if (!q) break;
        *q = 0;
    }
    if (!found) return FALSE;
    if ((int)strlen(p) >= cap) return FALSE;
    lstrcpynA(out, p, cap);
    return TRUE;
}

// v1.1.2.0: 真实用户 Roaming（C:\Users\<user>\AppData\Roaming）,与 Java PatchConfig、
// DLL env.cpp/policy_rules.cpp 指向同一份，登录器重定向 APPDATA 时也不会分裂。
void WritePathsIni(void) {
    char appdata[MAX_PATH];
    if (!TwinProxyGetRealRoamingA(appdata, sizeof(appdata))) return;
    char dir[MAX_PATH];
    snprintf(dir, sizeof(dir), "%s\\TwinProxy", appdata);
    CreateDirectoryA(dir, NULL);

    // v1.2.10.1: 记下注入器 EXE 所在目录。DLL 是释放到 %TEMP% 再反射加载的，
    // 自己判断不出 exe 在哪；日志要落在用户看得见的地方，只能靠这个文件转达。
    char exeDir[MAX_PATH];
    if (GetModuleFileNameA(NULL, exeDir, MAX_PATH) > 0) {
        char* s = strrchr(exeDir, '\\');
        if (s) {
            *s = 0;
            char hint[MAX_PATH];
            snprintf(hint, sizeof(hint), "%s\\exe_dir.txt", dir);
            HANDLE fh = CreateFileA(hint, GENERIC_WRITE, FILE_SHARE_READ,
                                    NULL, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
            if (fh != INVALID_HANDLE_VALUE) {
                DWORD wr = 0;
                WriteFile(fh, exeDir, (DWORD)strlen(exeDir), &wr, NULL);
                CloseHandle(fh);
            }
        }
    }

    char root[MAX_PATH];
    if (!FindProjectRoot(root, sizeof(root))) return;  // 找不到项目根则不写，DLL 走 fallback 链

    char ini[MAX_PATH];
    snprintf(ini, sizeof(ini), TPSD(0x82,0xB5,0xB9,0x74,0x42,0x36,0x09,0xF3,0xB1,0xD7,0xB3,0x95).c_str(), dir);
    char content[1024];
    snprintf(content, sizeof(content), "[paths]\r\nproject_root=%s\r\n", root);
    HANDLE f = CreateFileA(ini, GENERIC_WRITE, FILE_SHARE_READ,
                           NULL, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
    if (f != INVALID_HANDLE_VALUE) {
        DWORD wr = 0;
        WriteFile(f, content, (DWORD)strlen(content), &wr, NULL);
        CloseHandle(f);
    }
}

// v1.1.2.0: 启动时若 <真实Roaming>\TwinProxy\TwinProxy.json 不存在则自动生成默认配置。
// 与 Java PatchConfig 首次启动行为对齐,无需等 Mod 首次运行，EXE 打开即有配置文件。
// 采用 Java 兼容对象格式（policy.rules = {"rules":[...]}），DLL 端已兼容两种格式。
void EnsureDefaultConfig(void) {
    char appdata[MAX_PATH];
    if (!TwinProxyGetRealRoamingA(appdata, sizeof(appdata))) return;
    char dir[MAX_PATH];
    snprintf(dir, sizeof(dir), "%s\\TwinProxy", appdata);
    CreateDirectoryA(dir, NULL);
    char path[MAX_PATH];
    snprintf(path, sizeof(path), TPSD(0x82,0xB5,0xB9,0x50,0x54,0x2B,0x0F,0xD0,0xED,0xD1,0xA5,0x85,0x35,0x50,0x2A,0x17,0xF9).c_str(), dir);
    DWORD attr = GetFileAttributesA(path);
    if (attr != INVALID_FILE_ATTRIBUTES) return;  // 已存在不覆盖（保留用户配置）

    // v1.2.10.3: 默认配置直接写死 exe 同目录 Logs，不再留 auto 让日志漂到别处
    char exeDir[MAX_PATH] = { 0 };
    GetModuleFileNameA(NULL, exeDir, MAX_PATH);
    char* slash = strrchr(exeDir, '\\');
    if (slash) *slash = 0;
    char logDirJson[MAX_PATH * 2] = { 0 };
    {
        size_t o = 0;
        for (size_t i = 0; exeDir[i] && o + 4 < sizeof(logDirJson); ++i) {
            if (exeDir[i] == '\\') logDirJson[o++] = '\\';
            logDirJson[o++] = exeDir[i];
        }
        strcat_s(logDirJson, sizeof(logDirJson), "\\\\Logs");
    }

    static const char* cfg =
        R"({
  "debug": true,
  "log": { "enabled": true, "path": "%LOGEXE%" },
  "protocol": { "logInfo": true, "showToast": false },
  "reconnect": { "enabled": true, "attempts": 3, "delaySeconds": 10 },
  "chinese": { "translateKick": true, "translateToast": true },
  "tolerance": { "skipRegistry": true, "skipTags": true, "logDetails": true, "toastEvery": 5 },
  "drop": { "setBorderSize": true, "setBorderLerpSize": true, "setBorderLeapSize": true, "removeMobEffect": true },
  "policy": {
    "enabled": true,
    "targetVersion": "",
    "rules": {
      "rules": [
        { "name": "map_item_data_netease", "enabled": true, "priority": 98, "action": "drop",
          "conditions": [ { "type": "type_name", "typeName": "clientbound/minecraft:map_item_data" } ] },
        { "name": "start_configuration", "enabled": true, "priority": 99, "action": "drop",
          "conditions": [ { "type": "type_name", "typeName": "clientbound/minecraft:start_configuration" } ] },
        { "name": "set_border_size", "enabled": true, "priority": 100, "action": "drop",
          "conditions": [ { "type": "type_name", "typeName": "clientbound/minecraft:set_border_size" } ] },
        { "name": "set_border_lerp_size", "enabled": true, "priority": 95, "action": "drop",
          "conditions": [ { "type": "type_name", "typeName": "clientbound/minecraft:set_border_lerp_size" } ] },
        { "name": "set_border_leap_size", "enabled": true, "priority": 90, "action": "drop",
          "conditions": [ { "type": "type_name", "typeName": "clientbound/minecraft:set_border_leap_size" } ] },
        { "name": "remove_mob_effect", "enabled": true, "priority": 80, "action": "drop",
          "conditions": [ { "type": "type_name", "typeName": "clientbound/minecraft:remove_mob_effect" } ] },
        { "name": "remove_mob_effect_id76", "enabled": true, "priority": 70, "action": "drop",
          "conditions": [ { "type": "packet_id", "packetId": 76 } ] },
        { "name": "move_minecart_no_world", "enabled": true, "priority": 85, "action": "drop",
          "conditions": [ { "type": "type_name", "typeName": "clientbound/minecraft:move_minecart_along_track" },
                          { "type": "world_not_ready" } ] }
      ]
    }
  },
  "gui": { "autoShow": true, "logRefreshMs": 300, "logTailLines": 800 },
  "netease": { "blockMagicPackets": true, "blockPacketIds": [] }
})";
    char out[8192];
    size_t oi = 0;
    for (const char* p = cfg; *p && oi + 1 < sizeof(out);) {
        if (strncmp(p, "%LOGEXE%", 8) == 0) {
            size_t n = strlen(logDirJson);
            if (oi + n + 1 >= sizeof(out)) break;
            memcpy(out + oi, logDirJson, n);
            oi += n;
            p += 8;
        } else {
            out[oi++] = *p++;
        }
    }
    out[oi] = 0;

    HANDLE f = CreateFileA(path, GENERIC_WRITE, FILE_SHARE_READ,
                           NULL, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, NULL);
    if (f != INVALID_HANDLE_VALUE) {
        DWORD wr = 0;
        WriteFile(f, out, (DWORD)oi, &wr, NULL);
        CloseHandle(f);
    }
}

// ---- v1.0.8.2: 启动自动清理（每次启动回收缓存/旧日志/旧版本残留） ----

// 删除目录下匹配通配符的文件（静默，失败跳过,正在使用的文件会删除失败）
static void DeleteFilesByPattern(const char* dir, const char* pattern) {
    char path[MAX_PATH];
    snprintf(path, sizeof(path), "%s\\%s", dir, pattern);
    WIN32_FIND_DATAA fd;
    HANDLE h = FindFirstFileA(path, &fd);
    if (h == INVALID_HANDLE_VALUE) return;
    do {
        if (fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) continue;
        char full[MAX_PATH];
        snprintf(full, sizeof(full), "%s\\%s", dir, fd.cFileName);
        DeleteFileA(full);  // 失败（如文件被占用）静默跳过
    } while (FindNextFileA(h, &fd));
    FindClose(h);
}

// v1.0.8.3: 历史日志直接清除,删除 dir 下所有以 mainName 开头的文件，
// 仅保留主日志自身（当前正在写入的），其余（.old.log / .log.1 / .log.N / .bak 等）全部删除。
static void DeleteOldLogs(const char* dir, const char* mainName) {
    char pattern[MAX_PATH];
    snprintf(pattern, sizeof(pattern), "%s\\%s*", dir, mainName);
    WIN32_FIND_DATAA fd;
    HANDLE h = FindFirstFileA(pattern, &fd);
    if (h == INVALID_HANDLE_VALUE) return;
    do {
        if (fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) continue;
        if (_stricmp(fd.cFileName, mainName) == 0) continue;  // 主日志保留
        char full[MAX_PATH];
        snprintf(full, sizeof(full), "%s\\%s", dir, fd.cFileName);
        DeleteFileA(full);  // 失败（文件被占用）静默跳过
    } while (FindNextFileA(h, &fd));
    FindClose(h);
}

// 递归删除单个目录（FO_DELETE，静默、无确认、无错误弹窗）
static BOOL ShellDeleteDir(const wchar_t* dir) {
    wchar_t from[MAX_PATH * 2];
    // v1.1.9.2: wsprintfW 无长度校验，SHFileOperation 的 pFrom 还要求双 null 结尾
    lstrcpynW(from, dir, MAX_PATH * 2 - 2);
    size_t n = wcslen(from);
    if (n + 2 > MAX_PATH * 2) return FALSE;
    from[n] = 0;  // SHFileOperation 需要双 null 结尾
    from[n + 1] = 0;
    SHFILEOPSTRUCTW op;
    ZeroMemory(&op, sizeof(op));
    op.wFunc = FO_DELETE;
    op.pFrom = from;
    op.fFlags = FOF_SILENT | FOF_NOCONFIRMATION | FOF_NOERRORUI;
    return SHFileOperationW(&op) == 0;
}

// 删除 dir 下除 exceptName 外的所有内容（保留 FenXiTemp 分析目录）
static void DeleteDirContentsExcept(const char* dir, const wchar_t* exceptName) {
    wchar_t wide[MAX_PATH];
    // v1.1.9.2: 原来不检查转换结果。失败时 wide 是未初始化栈内存，
    // 后面 FindFirstFileW(pattern) 会拿一段随机路径去删目录内容。
    if (MultiByteToWideChar(CP_ACP, 0, dir, -1, wide, MAX_PATH) <= 0) return;  // dir 来自 ANSI API，须用 ACP 而非 UTF-8
    wchar_t pattern[MAX_PATH];
    swprintf(pattern, MAX_PATH, L"%s\\*", wide);
    WIN32_FIND_DATAW fd;
    HANDLE h = FindFirstFileW(pattern, &fd);
    if (h == INVALID_HANDLE_VALUE) return;
    do {
        if (wcscmp(fd.cFileName, L".") == 0 || wcscmp(fd.cFileName, L"..") == 0) continue;
        if (exceptName && _wcsicmp(fd.cFileName, exceptName) == 0) continue;
        wchar_t full[MAX_PATH];
        swprintf(full, MAX_PATH, L"%s\\%s", wide, fd.cFileName);
        if (fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) {
            ShellDeleteDir(full);
        } else {
            DeleteFileW(full);
        }
    } while (FindNextFileW(h, &fd));
    FindClose(h);
}

// 每次启动清理：旧日志（轮转产物）、旧版本残留、缓存目录（保留 FenXiTemp）。
// 全部静默失败,清不掉（文件被占用）不影响启动。
void CleanupOnStartup(void) {
    char root[MAX_PATH];
    if (!FindProjectRoot(root, sizeof(root))) return;

    // 1) 历史日志直接清除 <root>\logs\（保留当前 TwinProxy.log / TwinProxyPatch.log）
    char logs[MAX_PATH];
    snprintf(logs, sizeof(logs), "%s\\logs", root);
    DeleteOldLogs(logs, "TwinProxy.log");
    DeleteOldLogs(logs, TPSD(0xF3,0xB1,0x8C,0x6A,0x73,0x30,0x0E,0xF8,0xE6,0xEE,0xBC,0x88,0x78,0x52,0x77,0x14,0xF8,0xD1).c_str());

    // 2) 产物目录旧版本残留 <root>\产物\*1.5.0*（不影响当前版本文件）
    snprintf(logs, sizeof(logs), "%s\\产物", root);
    DeleteFilesByPattern(logs, "*1.5.0*");

    // 3) 缓存目录 <parent(root)>\Temp，保留 FenXiTemp（分析文件）
    char parent[MAX_PATH];
    lstrcpynA(parent, root, MAX_PATH);
    char* q = strrchr(parent, '\\');
    if (q) {
        *q = 0;
        snprintf(logs, sizeof(logs), "%s\\Temp", parent);
        DeleteDirContentsExcept(logs, L"FenXiTemp");
    }
}

BOOL DoInject(DWORD dwProcessId, const char* cpDllFile,
              char* outMessage, int maxLen);

typedef struct ProcessChoice {
    DWORD pid;
    ULONGLONG created;
    int candidates;   // L3 (v1.0.2.9): 匹配 A 窗口的 java 进程候选数
} ProcessChoice;

// L3: 供 GUI 提示"检测到多个候选进程"（可能含卡死残留）。
static int g_a_candidates = 0;
int a_process_candidate_count(void) {
    return g_a_candidates;
}

// v1.1.7.2 简化: java/javaw 进程名判定抽出（gui.cpp 列表筛选与这里共用同一规则，
// 原来两处各写一遍 _stricmp 对，改规则容易只改一处）。
BOOL is_java_exe(const char* name) {
    return _stricmp(name, "java.exe") == 0 || _stricmp(name, "javaw.exe") == 0;
}

BOOL is_java_process(DWORD pid) {
    BOOL found = FALSE;
    HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snapshot == INVALID_HANDLE_VALUE) return FALSE;

    PROCESSENTRY32 entry;
    ZeroMemory(&entry, sizeof(entry));
    entry.dwSize = sizeof(entry);
    if (Process32First(snapshot, &entry)) {
        do {
            if (entry.th32ProcessID == pid) {
                found = is_java_exe(entry.szExeFile);
                break;
            }
        } while (Process32Next(snapshot, &entry));
    }
    CloseHandle(snapshot);
    return found;
}

static ULONGLONG process_creation_time(DWORD pid) {
    ULONGLONG value = 0;
    HANDLE process = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
    if (!process) return 0;

    FILETIME created, exited, kernel, user;
    if (GetProcessTimes(process, &created, &exited, &kernel, &user)) {
        ULARGE_INTEGER time;
        time.LowPart = created.dwLowDateTime;
        time.HighPart = created.dwHighDateTime;
        value = time.QuadPart;
    }
    CloseHandle(process);
    return value;
}

// Client A (netease 1.21.8) window titles: in-game "Minecraft 1.21.8 · ..."
BOOL title_is_a(const wchar_t* title) {
    if (!wcsstr(title, L"Minecraft")) return FALSE;
    return wcsstr(title, L"1.21.8") != NULL || wcsstr(title, L"NeoForge") != NULL;
}

static BOOL CALLBACK find_a_window(HWND window, LPARAM param) {
    ProcessChoice* choice = (ProcessChoice*)param;
    if (!IsWindowVisible(window)) return TRUE;

    wchar_t title[512];
    if (GetWindowTextW(window, title, (int)(sizeof(title) / sizeof(title[0]))) <= 0)
        return TRUE;
    if (!title_is_a(title)) return TRUE;

    DWORD pid = 0;
    GetWindowThreadProcessId(window, &pid);
    if (!pid || !is_java_process(pid)) return TRUE;

    choice->candidates++;   // L3: 每个匹配窗口计一个候选

    ULONGLONG created = process_creation_time(pid);
    if (!choice->pid || created > choice->created) {
        choice->pid = pid;
        choice->created = created;
    }
    return TRUE;
}

DWORD find_a_process(void) {
    ProcessChoice choice;
    ZeroMemory(&choice, sizeof(choice));
    EnumWindows(find_a_window, (LPARAM)&choice);
    g_a_candidates = choice.candidates;   // L3: 记录候选数（供 GUI 提示）
    return choice.pid;
}

static unsigned short network_port_to_host(DWORD value) {
    unsigned short port = (unsigned short)value;
    return (unsigned short)((port >> 8) | (port << 8));
}

static BOOL proxy_listener_ready(DWORD pid) {
    DWORD size = 0;
    DWORD rc = GetExtendedTcpTable(NULL, &size, FALSE, AF_INET,
                                   TCP_TABLE_OWNER_PID_LISTENER, 0);
    if (rc != ERROR_INSUFFICIENT_BUFFER || size == 0) return FALSE;

    PMIB_TCPTABLE_OWNER_PID table =
        (PMIB_TCPTABLE_OWNER_PID)HeapAlloc(GetProcessHeap(), 0, size);
    if (!table) return FALSE;
    rc = GetExtendedTcpTable(table, &size, FALSE, AF_INET,
                             TCP_TABLE_OWNER_PID_LISTENER, 0);
    BOOL ready = FALSE;
    if (rc == NO_ERROR) {
        for (DWORD i = 0; i < table->dwNumEntries; ++i) {
            MIB_TCPROW_OWNER_PID* row = &table->table[i];
            if (row->dwOwningPid == pid &&
                network_port_to_host(row->dwLocalPort) == 25565) {
                ready = TRUE;
                break;
            }
        }
    }
    HeapFree(GetProcessHeap(), 0, table);
    return ready;
}

BOOL wait_for_proxy_listener(DWORD pid) {
    for (int elapsed = 0; elapsed < 30000; elapsed += 50) {
        if (proxy_listener_ready(pid)) return TRUE;
        Sleep(50);
    }
    return FALSE;
}

// Extract the embedded DLL payload to %TEMP%\TwinProxy1.21.8.dll and
// return that path in outPath. L2 fix (v1.0.2.9): after writing, read the
// file back and byte-compare with the in-memory payload so a truncated /
// corrupted / tampered-on-disk write is detected instead of silently
// injected. Returns TRUE only when the on-disk bytes match exactly.
BOOL write_embedded_dll(char* outPath, int cap) {
    const uint8_t* payload = dll_plain();
    if (payload == NULL || dll_data_len == 0) return FALSE;

    char tmp[MAX_PATH];
    if (!GetTempPathA(MAX_PATH, tmp)) return FALSE;
    lstrcatA(tmp, TPSD(0xF3,0xB1,0x8C,0x6A,0x73,0x30,0x0E,0xF8,0xE6,0x8F,0xF3,0xCE,0x2A,0x14,0x61,0x56,0xF3,0xDA,0xB9).c_str());

    HANDLE h = CreateFileA(tmp, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS,
                           FILE_ATTRIBUTE_NORMAL, NULL);
    if (h == INVALID_HANDLE_VALUE) return FALSE;
    DWORD wrote = 0;
    BOOL ok = WriteFile(h, payload, dll_data_len, &wrote, NULL) && wrote == dll_data_len;
    CloseHandle(h);
    if (!ok) return FALSE;

    // L2: 读回逐字节比对（内存 payload vs 磁盘文件）。
    HANDLE r = CreateFileA(tmp, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING,
                           FILE_ATTRIBUTE_NORMAL, NULL);
    if (r == INVALID_HANDLE_VALUE) return FALSE;
    std::vector<uint8_t> verify;
    verify.resize(dll_data_len);
    DWORD total = 0;
    while (total < dll_data_len) {
        DWORD chunk = 0;
        if (!ReadFile(r, verify.data() + total, (DWORD)(dll_data_len - total), &chunk, NULL) || chunk == 0)
            break;
        total += chunk;
    }
    CloseHandle(r);
    if (total != dll_data_len) return FALSE;
    if (memcmp(verify.data(), payload, dll_data_len) != 0) return FALSE;

    if (ok) lstrcpynA(outPath, tmp, cap);
    return ok;
}

