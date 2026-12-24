// TwinProxy.exe 内嵌 Web 监控面板 , 监听 127.0.0.1:60215
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <tlhelp32.h>
#include <shellapi.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <stdlib.h>
#include <string>
#include <fstream>
#include <sstream>
#include <vector>
#include <thread>
#include "RoamingPath.h"   // v1.1.2.0: 真实用户 Roaming
#include "str_crypt.h"     // v1.2.2.2: 编译期字符串加密（TPS）
#include <atomic>
#include <mutex>
#pragma comment(lib, "ws2_32.lib")

// 路径解析（与 cli.cpp WritePathsIni / DLL env.cpp 同源）
BOOL FindProjectRoot(char* out, int cap);

// 配置里的日志目录（TwinProxy.json 的 log.path）。面板以前只认 project_root\logs，
// 配置改到 产物\Logs 后就一直读着旧目录的空文件。
static bool ReadConfiguredLogDir(std::string& out) {
    char roaming[MAX_PATH];
    if (!TwinProxyGetRealRoamingA(roaming, sizeof(roaming))) return false;
    std::ifstream f(std::string(roaming) + "\\TwinProxy\\TwinProxy.json", std::ios::binary);
    if (!f.is_open()) return false;
    std::string text((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
    size_t logPos = text.find("\"log\"");
    if (logPos == std::string::npos) return false;
    size_t k = text.find("\"path\"", logPos);
    if (k == std::string::npos) return false;
    size_t c = text.find(':', k);
    if (c == std::string::npos) return false;
    size_t q1 = text.find('"', c);
    if (q1 == std::string::npos) return false;
    size_t q2 = text.find('"', q1 + 1);
    if (q2 == std::string::npos) return false;
    std::string v = text.substr(q1 + 1, q2 - q1 - 1), r;
    for (size_t i = 0; i < v.size(); ++i) {
        if (v[i] == '\\' && i + 1 < v.size()) {
            char ch = v[++i];
            r += (ch == 'n' ? '\n' : ch == 't' ? '\t' : ch);
        } else {
            r += v[i];
        }
    }
    if (r.size() < 3) return false;
    // json 是 UTF-8，ifstream/CreateFileA 走 ANSI 代码页，中文目录得先转一次
    int wn = MultiByteToWideChar(CP_UTF8, 0, r.c_str(), -1, NULL, 0);
    if (wn > 0) {
        std::wstring w(wn, L'\0');
        if (MultiByteToWideChar(CP_UTF8, 0, r.c_str(), -1, &w[0], wn) > 0) {
            int an = WideCharToMultiByte(CP_ACP, 0, w.c_str(), -1, NULL, 0, NULL, NULL);
            if (an > 0) {
                std::string a(an, '\0');
                if (WideCharToMultiByte(CP_ACP, 0, w.c_str(), -1, &a[0], an, NULL, NULL) > 0)
                    r.assign(a.c_str());
            }
        }
    }
    out = r;
    return true;
}

static std::string ResolveLogPathExe(const char* sub) {
    const char* envDir = getenv("TWINPROXY_LOG_DIR");
    if (envDir && *envDir) return std::string(envDir) + sub;
    // 配置 log.path 优先，实际日志就写在那儿；sub 形如 "\logs\xxx.log"，命中时去掉 "\logs"
    std::string cfgDir;
    if (ReadConfiguredLogDir(cfgDir)) {
        std::string s(sub);
        size_t p = s.find("\\logs\\");
        if (p != std::string::npos) s = s.substr(p + 5);
        return cfgDir + s;
    }
    char root[MAX_PATH];
    if (FindProjectRoot(root, sizeof(root))) return std::string(root) + sub;
    char roaming[MAX_PATH];
    if (TwinProxyGetRealRoamingA(roaming, sizeof(roaming))) return std::string(roaming) + sub;
    return std::string("C:") + sub;
}
// v1.1.0.4 fix: DLL(env.cpp)/Mod(PatchLog.java) 日志已统一到 <project_root>\logs，
// 面板读取路径同步，避免读旧位置 TwinProxyMain\logs / TwinProxyMod\logs 的过期文件。
static std::string DllLogPath() { return ResolveLogPathExe(TPSD(0xFB,0xAA,0x8A,0x63,0x50,0x1E,0x35,0xF7,0xF6,0xD0,0x8D,0x8E,0x74,0x42,0x20,0x56,0xFB,0xD9,0xB2).c_str()); }
static std::string ModLogPath() { return ResolveLogPathExe(TPSD(0xFB,0xAA,0x8A,0x63,0x50,0x1E,0x35,0xF7,0xF6,0xD0,0x8D,0x8E,0x74,0x42,0x20,0x28,0xF6,0xC2,0xB6,0x9C,0x3D,0x5E,0x3E,0x17).c_str()); }

// 只读文件尾部（防大日志卡面板）
static std::vector<std::string> ReadTailLines(const std::string& path, int maxLines, long long maxBytes) {
    std::vector<std::string> lines;
    std::ifstream f(path, std::ios::binary);
    if (!f.is_open()) return lines;
    f.seekg(0, std::ios::end);
    std::streamoff len = f.tellg();
    if (len < 0) len = 0;
    std::streamoff start = len > maxBytes ? len - maxBytes : 0;
    f.seekg(start, std::ios::beg);
    std::string text;
    text.reserve(static_cast<size_t>(len - start));
    text.assign(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
    if (start > 0) {
        size_t nl = text.find('\n');
        if (nl != std::string::npos) text.erase(0, nl + 1);
    }
    std::istringstream ss(text);
    std::string line;
    while (std::getline(ss, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        lines.push_back(line);
    }
    if ((int)lines.size() > maxLines) lines.erase(lines.begin(), lines.end() - maxLines);
    return lines;
}

static void JsonEscape(std::string& out, const std::string& in) {
    for (char c : in) {
        if (c == '"' || c == '\\') out += '\\';
        out += c;
    }
}

// 页面（与 DLL 内嵌面板同一视觉；claim 由日志关键字推导，0=空闲）
#include "web_panel_html.inc"

static const std::string& HtmlPage() {
    static std::string cached;
    static std::once_flag once;
    std::call_once(once, []() {
        cached.resize(kHtmlEncLen);
        for (unsigned int i = 0; i < kHtmlEncLen; ++i) {
            cached[i] = (char)(kHtmlEnc[i] ^ (unsigned char)(kHtmlKey + i * 31));
        }
    });
    return cached;
}

// API 数据
static const long long STATE_WINDOW_SEC = 600;

// 解析行首 "[YYYY-MM-DD HH:MM:SS.mmm]"，失败返回 0
static long long LineEpoch(const std::string& l) {
    if (l.size() < 19 || l[0] != '[') return 0;
    int Y = 0, M = 0, D = 0, h = 0, m = 0, s = 0;
    if (sscanf(l.c_str(), "[%d-%d-%d %d:%d:%d", &Y, &M, &D, &h, &m, &s) != 6) return 0;
    if (Y < 2000 || M < 1 || M > 12 || D < 1 || D > 31) return 0;
    struct tm t;
    memset(&t, 0, sizeof(t));
    t.tm_year = Y - 1900; t.tm_mon = M - 1; t.tm_mday = D;
    t.tm_hour = h; t.tm_min = m; t.tm_sec = s; t.tm_isdst = -1;
    time_t tt = mktime(&t);
    return tt > 0 ? (long long)tt : 0;
}

// 文件最后写入距今多少秒（失败返回 -1）
static long long FileAgeSec(const std::string& p) {
    WIN32_FILE_ATTRIBUTE_DATA fad;
    if (!GetFileAttributesExA(p.c_str(), GetFileExInfoStandard, &fad)) return -1;
    ULARGE_INTEGER w;
    w.LowPart = fad.ftLastWriteTime.dwLowDateTime;
    w.HighPart = fad.ftLastWriteTime.dwHighDateTime;
    FILETIME nowFt;
    GetSystemTimeAsFileTime(&nowFt);
    ULARGE_INTEGER n;
    n.LowPart = nowFt.dwLowDateTime;
    n.HighPart = nowFt.dwHighDateTime;
    long long d = ((long long)n.QuadPart - (long long)w.QuadPart) / 10000000LL;
    return d < 0 ? 0 : d;
}

// 本地日历日序号，用于"只认当天日志"判定（跨天旧日志不参与当前状态）
static int DayIndex(long long ep) {
    time_t t = (time_t)ep;
    struct tm tmv;
    localtime_s(&tmv, &t);
    return tmv.tm_year * 400 + tmv.tm_yday;
}

// v1.1.9.9: 直接查「有没有 java 进程加载了 TwinProxy 的 DLL」。
static bool DllLoadedInAnyJava() {
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return false;
    PROCESSENTRY32W pe;
    memset(&pe, 0, sizeof(pe));
    pe.dwSize = sizeof(pe);
    bool found = false;
    if (Process32FirstW(snap, &pe)) {
        do {
            if (_wcsicmp(pe.szExeFile, L"javaw.exe") != 0 && _wcsicmp(pe.szExeFile, L"java.exe") != 0)
                continue;
            HANDLE hm = CreateToolhelp32Snapshot(TH32CS_SNAPMODULE | TH32CS_SNAPMODULE32, pe.th32ProcessID);
            if (hm == INVALID_HANDLE_VALUE) continue;   // 权限不足或进程已退出
            MODULEENTRY32W me;
            memset(&me, 0, sizeof(me));
            me.dwSize = sizeof(me);
            if (Module32FirstW(hm, &me)) {
                do {
                    std::wstring name = me.szModule;
                    if (name.find(L"TwinProxy") != std::wstring::npos) { found = true; break; }
                } while (Module32NextW(hm, &me));
            }
            CloseHandle(hm);
        } while (!found && Process32NextW(snap, &pe));
    }
    CloseHandle(snap);
    return found;
}

// v1.2.3.6: 存活判定缓存。DllLoadedInAnyJava() 要快照全部进程、再对每个 java 进程
static bool DllLoadedInAnyJavaCached() {
    static std::mutex mtx;
    static bool cachedValue = false;
    static unsigned long long cachedAt = 0;
    static bool primed = false;
    unsigned long long now = GetTickCount64();
    std::lock_guard<std::mutex> lk(mtx);
    if (primed && now - cachedAt < 2000ULL) {
        return cachedValue;
    }
    cachedValue = DllLoadedInAnyJava();
    cachedAt = now;
    primed = true;
    return cachedValue;
}

// v1.2.3.6: 面板刷新节奏真正接上配置。
struct GuiTuning { int refreshMs; int tailLines; ULONGLONG at; };
static GuiTuning g_guiTuning = { 300, 800, 0 };

static int ScanJsonInt(const std::string& text, const std::string& key, int def, int minV, int maxV) {
    std::string pat = std::string("\"") + key + "\"";
    size_t p = text.find(pat);
    if (p == std::string::npos) return def;
    p = text.find(':', p + pat.size());
    if (p == std::string::npos) return def;
    ++p;
    while (p < text.size() && (text[p] == ' ' || text[p] == '\t' || text[p] == '\r' || text[p] == '\n')) ++p;
    long v = 0;
    bool any = false;
    while (p < text.size() && text[p] >= '0' && text[p] <= '9' && v < 1000000) {
        v = v * 10 + (text[p] - '0');
        ++p;
        any = true;
    }
    if (!any) return def;
    if (v < minV) v = minV;
    if (v > maxV) v = maxV;
    return static_cast<int>(v);
}

static const GuiTuning& GuiTuningCached() {
    ULONGLONG now = GetTickCount64();
    if (g_guiTuning.at != 0 && now - g_guiTuning.at < 3000) return g_guiTuning;
    std::string text;
    char roaming[MAX_PATH] = { 0 };
    if (TwinProxyGetRealRoamingA(roaming, sizeof(roaming))) {
        std::string p = std::string(roaming) + "\\TwinProxy\\TwinProxy.json";
        std::ifstream f(p, std::ios::binary);
        if (f.is_open()) {
            std::ostringstream ss;
            ss << f.rdbuf();
            text = ss.str();
        }
    }
    // 50ms 以下浏览器端会自己节流，上限 5s 与 4000 行（再多就超出 400KB 尾部窗口）
    g_guiTuning.refreshMs = ScanJsonInt(text, TPSD(0xCB,0xA9,0x82,0x56,0x46,0x24,0x13,0xE5,0xEC,0xD6,0x90,0x8F), 300, 50, 5000);
    g_guiTuning.tailLines = ScanJsonInt(text, TPSD(0xCB,0xA9,0x82,0x50,0x42,0x2B,0x0D,0xCC,0xF6,0xD0,0xB8,0x8F), 800, 100, 4000);
    g_guiTuning.at = now;
    return g_guiTuning;
}

static std::string BuildLogJsonExe() {
    // 状态判定要看更长的尾部窗口：转发期间 FWD 行很快把显示窗口刷满，
    // 会把一次性的 "B channelActive" 挤出窗口，导致 B 明明连着却显示"等待中"。
    // v1.2.3.6: 显示行数改由 gui.logTailLines 决定，扫描窗口再往下多留一段给状态判定。
    const GuiTuning& tune = GuiTuningCached();
    int scanLines = tune.tailLines + 1200;
    if (scanLines > 4000) scanLines = 4000;
    std::vector<std::string> all = ReadTailLines(DllLogPath(), scanLines, 400 * 1024);
    size_t showFrom = all.size() > (size_t)tune.tailLines ? all.size() - tune.tailLines : 0;
    std::string linesJson = "[";
    for (size_t i = showFrom; i < all.size(); ++i) {
        if (i > showFrom) linesJson += ",";
        linesJson += "\"";
        std::string esc;
        JsonEscape(esc, all[i]);
        linesJson += esc;
        linesJson += "\"";
    }
    linesJson += "]";

    long long total = 0, fwd = 0, skip = 0, err = 0;
    int bUp = 0, bDropped = 0, claimSeen = -1, aLocked = 0;
    std::string lastErr;
    long long now = (long long)time(NULL);
    long long age = FileAgeSec(DllLogPath());
    // v1.1.9.9: 以「java 进程里真有 TwinProxy 模块」为准；日志年龄只作兜底
    // （模块枚举因权限失败时，30 秒内写过日志仍认为活着，避免反过来误报未运行）。
    bool dllLoaded = DllLoadedInAnyJavaCached();
    bool dllAlive = dllLoaded || (age >= 0 && age <= 30);
    // DLL 是注入进 A 的 Java 进程里的：DLL 还在写日志就说明 A 进程还活着，A 默认在线；
    // 只有今天日志里出现 "A channelInactive" 才判 A 掉线。这样 A 静默跑图、
    // 日志被刷出 500 行窗口，都不会把 A 误判成未连接。
    int aUp = dllAlive ? 1 : 0;

    std::vector<std::string> tail;
    for (const std::string& line : all) {
        ++total;
        if (line.find("FWD:") != std::string::npos) ++fwd;
        else if (line.find("SKIP") != std::string::npos) ++skip;
        if (line.find("ERROR") != std::string::npos || line.find("Exception") != std::string::npos) ++err;
        if (tail.size() >= 20) tail.erase(tail.begin());
        tail.push_back(line);

        if (!dllAlive) continue;
        long long e = LineEpoch(line);
        if (e <= 0 || e - now > 60) continue;                     // 无时间戳 / 时钟偏差
        if (DayIndex(e) != DayIndex(now)) continue;               // 只认当天的行，跨天旧日志不参与
        if (now - e <= STATE_WINDOW_SEC &&
            (line.find("ERROR") != std::string::npos || line.find("Exception") != std::string::npos))
            lastErr = line;
        // 4000 行窗口可能跨过好几次注入。每次 "B server installed" 都是一次新的注入会话，
        // 之前那个会话里 B 连过又断的事实不能算到本次头上，所以在这里把 B/控制权状态清零。
        if (line.find("START: B server installed") != std::string::npos) {
            bUp = 0; bDropped = 0; claimSeen = -1; aLocked = 0;
        }
        if (line.find("BServer: B channelActive") != std::string::npos) { bUp = 1; bDropped = 0; }
        else if (line.find("BServer: B channelInactive") != std::string::npos) { bUp = 0; bDropped = 1; }
        else if (line.find("FWD:") != std::string::npos) { bUp = 1; bDropped = 0; }   // 正在搬运即 B 必然连着
        if (line.find("inputlock: A window set") != std::string::npos) aLocked = 1;
        else if (line.find("inputlock: A window restored") != std::string::npos) aLocked = 0;
        if (line.find("Attach: before-packet_handler") != std::string::npos) aUp = 1;
        else if (line.find("A channelInactive") != std::string::npos) aUp = 0;

        size_t cp = line.find("claim: ");
        if (cp != std::string::npos) {
            size_t ar = line.find("->", cp);
            if (ar != std::string::npos) {
                size_t s = ar + 2;
                while (s < line.size() && (line[s] == ' ' || line[s] == '\t')) ++s;
                if (line.compare(s, 9, "A_CONTROL") == 0) claimSeen = 1;
                else if (line.compare(s, 9, "B_CONTROL") == 0) claimSeen = 2;
                else if (line.compare(s, 9, "SUSPENDED") == 0) claimSeen = 3;
                else if (line.compare(s, 4, "NONE") == 0) claimSeen = 0;
            }
        }
    }

    // 控制权三档：B 连着才看日志仲裁；B 没连但 A 的输入已被注入器锁掉（等 B 进来接管）→ B 待接入；
    // 其余情况控制权在 A 手里（A 没起来就是空闲）。这样面板不会在"A 被锁死"时谎称 A 控制。
    int claim;
    if (bUp) claim = (claimSeen >= 0 ? claimSeen : 2);
    else if (aLocked) claim = 4;
    else claim = (aUp ? 1 : 0);

    const char* stateA = aUp ? "已连接" : "未连接";
    const char* cA = aUp ? "ok" : "idle";
    const char *stateB, *cB;
    if (bUp) { stateB = "已连接"; cB = "ok"; }
    else if (bDropped) { stateB = "已断开"; cB = "err"; }
    else if (aUp) { stateB = "等待中"; cB = "warn"; }
    else { stateB = "未连接"; cB = "idle"; }

    const char *stateP, *cP;
    if (bUp) { stateP = "转发中"; cP = "ok"; }
    else if (aUp) { stateP = "等待 B 连接"; cP = "warn"; }
    else if (dllAlive) { stateP = "待机"; cP = "idle"; }
    else { stateP = "未运行"; cP = "idle"; }

    static const char* kClaimText[5] = { "空闲", "A控制", "B控制", "暂停", "B 待接入" };
    static const char* kClaimCls[5]  = { "idle", "warn", "ok", "err", "warn" };
    int ci = (claim >= 0 && claim <= 4) ? claim : 0;

    std::string joined, esc, escErr;
    for (size_t i = 0; i < tail.size(); ++i) {
        if (i) joined += " ";
        joined += tail[i];
    }
    JsonEscape(esc, joined);
    JsonEscape(escErr, lastErr);

    return "{\"lines\":" + linesJson + ",\"fwd\":" + std::to_string(fwd) + ",\"skip\":" +
           std::to_string(skip) + ",\"err\":" + std::to_string(err) + ",\"total\":" +
           std::to_string(total) + ",\"claim\":" + std::to_string(claim) + ",\"bUp\":" +
           std::to_string(bUp) + ",\"aUp\":" + std::to_string(aUp) +
           ",\"refreshMs\":" + std::to_string(tune.refreshMs) +
           ",\"tailLines\":" + std::to_string(tune.tailLines) +
           ",\"dllAlive\":" + std::to_string(dllAlive ? 1 : 0) +
           ",\"ageSec\":" + std::to_string(age < 0 ? -1 : age) +
           ",\"stateA\":\"" + stateA + "\",\"cA\":\"" + cA + "\"" +
           ",\"stateB\":\"" + stateB + "\",\"cB\":\"" + cB + "\"" +
           ",\"stateProxy\":\"" + stateP + "\",\"cP\":\"" + cP + "\"" +
           ",\"stateClaim\":\"" + kClaimText[ci] + "\",\"cClaim\":\"" + kClaimCls[ci] + "\"" +
           ",\"stateErr\":\"" + (escErr.empty() ? "-" : escErr) + "\"" +
           ",\"tail\":\"" + esc + "\",\"lastErr\":\"" + escErr + "\"}";
}

// 方块表导出开关（网页控制）
static std::string DumpProjectRoot() {
    char roaming[MAX_PATH];
    if (TwinProxyGetRealRoamingA(roaming, sizeof(roaming))) {
        char ini[MAX_PATH];
        snprintf(ini, sizeof(ini), TPSD(0x82,0xB5,0xB9,0x50,0x54,0x2B,0x0F,0xD0,0xED,0xD1,0xA5,0x85,0x47,0x4A,0x38,0x0C,0xFF,0xC5,0xFB,0x9D,0x7D,0x5B).c_str(), roaming);
        std::ifstream f(ini);
        if (f.is_open()) {
            std::string line;
            while (std::getline(f, line)) {
                if (!line.empty() && line.back() == '\r') line.pop_back();
                if (line.empty() || line[0] == '[' || line[0] == ';' || line[0] == '#') continue;
                size_t eq = line.find('=');
                if (eq == std::string::npos) continue;
                std::string k = line.substr(0, eq);
                std::string v = line.substr(eq + 1);
                while (!k.empty() && (k.back() == ' ' || k.back() == '\t')) k.pop_back();
                size_t b = v.find_first_not_of(" \t");
                v = (b == std::string::npos) ? std::string() : v.substr(b);
                if (k == "project_root" && !v.empty()) return v;
            }
        }
    }
    char buf[MAX_PATH];
    if (FindProjectRoot(buf, sizeof(buf))) return std::string(buf);
    return std::string();
}

static std::string DumpStatusJson(bool arm) {
    std::string root = DumpProjectRoot();
    std::string out = "{\"root\":\"";
    std::string esc;
    JsonEscape(esc, root);
    out += esc;
    out += "\"";
    if (root.empty()) { out += ",\"error\":\"project_root not found\"}"; return out; }

    std::string flagPath = root + TPSD(0xFB,0xA2,0x90,0x69,0x53,0x1D,0x03,0xEC,0xF0,0xDD,0xB6,0x8F,0x35,0x55,0x37);
    bool armed = false;
    if (arm) {
        HANDLE h = CreateFileA(flagPath.c_str(), GENERIC_WRITE, FILE_SHARE_READ, NULL,
                               CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
        if (h != INVALID_HANDLE_VALUE) { CloseHandle(h); armed = true; }
    }
    bool flagExists = GetFileAttributesA(flagPath.c_str()) != INVALID_FILE_ATTRIBUTES;

    std::string dumpPath = root + TPSD(0xFB,0xAA,0x8A,0x63,0x50,0x1E,0x03,0xEC,0xF0,0xDD,0xB6,0xA3,0x69,0x5F,0x3E,0x11,0xE4,0xC2,0xA7,0x8D,0x4C,0x56,0x24,0x1D,0xFF,0x80,0xA7,0x9F,0x64,0x44);
    WIN32_FILE_ATTRIBUTE_DATA fad;
    bool dumpExists = GetFileAttributesExA(dumpPath.c_str(), GetFileExInfoStandard, &fad) != FALSE;
    long long ageSec = -1;
    unsigned long long size = 0;
    if (dumpExists) {
        size = ((unsigned long long)fad.nFileSizeHigh << 32) | fad.nFileSizeLow;
        FILETIME now;
        GetSystemTimeAsFileTime(&now);
        ULARGE_INTEGER a, b;
        a.LowPart = now.dwLowDateTime; a.HighPart = now.dwHighDateTime;
        b.LowPart = fad.ftLastWriteTime.dwLowDateTime; b.HighPart = fad.ftLastWriteTime.dwHighDateTime;
        ageSec = (a.QuadPart > b.QuadPart) ? (long long)((a.QuadPart - b.QuadPart) / 10000000ULL) : 0;
    }
    bool ok = false;
    long long total = -1, emitted = -1;
    std::string stage;
    if (dumpExists) {
        std::ifstream f(dumpPath, std::ios::binary);
        char head[8192];
        f.read(head, sizeof(head) - 1);
        size_t n = (size_t)f.gcount();
        head[n] = 0;
        std::string s(head, n);
        // v1.2.0.3: 原来这里写死找 "\"ok\":true"、"\t\t\"stage\":\"..."，
        auto findKeyValue = [&s](const char* key, size_t* vpos) -> bool {
            std::string pat = std::string("\"") + key + "\"";
            size_t p = s.find(pat);
            if (p == std::string::npos) return false;
            p = s.find(':', p + pat.size());
            if (p == std::string::npos) return false;
            ++p;
            while (p < s.size() && (s[p] == ' ' || s[p] == '\t' || s[p] == '\r' || s[p] == '\n')) ++p;
            *vpos = p;
            return p < s.size();
        };

        size_t vp = 0;
        if (findKeyValue("ok", &vp)) ok = s.compare(vp, 4, "true") == 0;

        if (findKeyValue("total", &vp)) total = atoll(s.c_str() + vp);
        if (findKeyValue("emitted", &vp)) emitted = atoll(s.c_str() + vp);

        if (findKeyValue("stage", &vp) && s[vp] == '"') {
            size_t e = s.find('"', vp + 1);
            if (e != std::string::npos) stage = s.substr(vp + 1, e - vp - 1);
        }
    }
    std::string se;
    JsonEscape(se, stage);
    char tail[320];
    snprintf(tail, sizeof(tail),
             ",\"armed\":%s,\"flagExists\":%s,\"dumpExists\":%s,\"dumpAge\":%lld,\"size\":%llu,"
             "\"ok\":%s,\"total\":%lld,\"emitted\":%lld,\"stage\":\"%s\"}",
             armed ? "true" : "false", flagExists ? "true" : "false", dumpExists ? "true" : "false",
             ageSec, size, ok ? "true" : "false", total, emitted, se.c_str());
    out += tail;
    return out;
}

// EXE 自重诊断（v1.2.1.8）

static void PutVarInt(std::vector<unsigned char>& v, int val) {
    unsigned int u = (unsigned int)val;
    do {
        unsigned char b = (unsigned char)(u & 0x7F);
        u >>= 7;
        if (u) b |= 0x80;
        v.push_back(b);
    } while (u);
}

static bool RecvVarIntSock(SOCKET s, int& out) {
    int num = 0, res = 0;
    unsigned char b = 0;
    do {
        int r = recv(s, (char*)&b, 1, 0);
        if (r != 1) return false;
        res |= (b & 0x7F) << (7 * num);
        if (++num > 5) return false;
    } while (b & 0x80);
    out = res;
    return true;
}

struct DiagSlp {
    bool answered = false;
    std::string detail;
    int protocol = -1;
    std::string version;
};

// v1.2.1.8: 服务器列表「显示无效」能不能复现，只有真发一次 SLP 才知道。
// 只 connect 成功没有意义 , 端口开着但不回 status，列表照样是红的。
static DiagSlp ProbeStatusPort() {
    DiagSlp r;
    SOCKET s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (s == INVALID_SOCKET) { r.detail = "25565 探测失败：socket() 出错"; return r; }
    sockaddr_in a;
    memset(&a, 0, sizeof(a));
    a.sin_family = AF_INET;
    a.sin_port = htons(25565);
    a.sin_addr.s_addr = inet_addr("127.0.0.1");
    if (connect(s, (sockaddr*)&a, sizeof(a)) != 0) {
        r.detail = "25565 无人监听：A 端没进世界，或 DLL 已退出";
        closesocket(s);
        return r;
    }
    DWORD tmo = 1200;
    setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, (const char*)&tmo, sizeof(tmo));

    // handshake(nextState=1) + status request
    std::vector<unsigned char> pkt;
    PutVarInt(pkt, 0);                 // packet id
    PutVarInt(pkt, -1);                // protocol: -1 只要状态
    const char* host = "127.0.0.1";
    PutVarInt(pkt, (int)strlen(host));
    pkt.insert(pkt.end(), host, host + strlen(host));
    pkt.push_back(0x63);               // 25565 大端高字节
    pkt.push_back(0xDD);               // 低字节
    PutVarInt(pkt, 1);                 // next state = status
    std::vector<unsigned char> out;
    PutVarInt(out, (int)pkt.size());
    out.insert(out.end(), pkt.begin(), pkt.end());
    out.push_back(0x01);
    out.push_back(0x00);               // status request

    size_t off = 0;
    while (off < out.size()) {
        int n = send(s, (const char*)out.data() + off, (int)(out.size() - off), 0);
        if (n <= 0) { r.detail = "25565 端口开着，但发送握手就断了"; closesocket(s); return r; }
        off += (size_t)n;
    }
    int len = 0;
    if (!RecvVarIntSock(s, len) || len <= 0 || len > 8388608) {
        r.detail = "25565 端口开着，但不回 status（ping 超时/被丢弃）";
        closesocket(s);
        return r;
    }
    std::string body((size_t)len, '\0');
    int got = 0;
    while (got < len) {
        int n = recv(s, &body[(size_t)got], len - got, 0);
        if (n <= 0) break;
        got += n;
    }
    closesocket(s);
    if (got < len) { r.detail = "25565 应答不完整（只回了半包）"; return r; }

    size_t p = 0;
    auto rdVi = [&body, &p](long long& v) -> bool {
        int num = 0;
        long long res = 0;
        unsigned char b = 0;
        do {
            if (p >= body.size()) return false;
            b = (unsigned char)body[p++];
            res |= (long long)(b & 0x7F) << (7 * num);
            if (++num > 5) return false;
        } while (b & 0x80);
        v = res;
        return true;
    };
    long long pid = 0;
    if (!rdVi(pid) || pid != 0) { r.detail = "25565 回了非 status 首包（packet id 异常）"; return r; }
    long long jlen = 0;
    if (!rdVi(jlen) || jlen <= 0) { r.detail = "25565 应答里没有 JSON"; return r; }
    std::string js = body.substr(p, (size_t)jlen);
    r.answered = true;

    size_t vp = js.find("\"version\"");
    if (vp != std::string::npos) {
        size_t np = js.find("\"name\"", vp);
        if (np != std::string::npos) {
            size_t q1 = js.find('"', np + 6);
            if (q1 != std::string::npos) {
                size_t q2 = js.find('"', q1 + 1);
                if (q2 != std::string::npos) r.version = js.substr(q1 + 1, q2 - q1 - 1);
            }
        }
        size_t pp = js.find("\"protocol\"", vp);
        if (pp != std::string::npos) {
            size_t c = js.find(':', pp);
            if (c != std::string::npos) r.protocol = atoi(js.c_str() + c + 1);
        }
    }
    char buf[256];
    snprintf(buf, sizeof(buf), "25565 应答正常：%s (protocol %d)",
             r.version.empty() ? "版本未知" : r.version.c_str(), r.protocol);
    r.detail = buf;
    return r;
}

static std::vector<std::string> InjectedJavaList() {
    std::vector<std::string> list;
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return list;
    PROCESSENTRY32W pe;
    memset(&pe, 0, sizeof(pe));
    pe.dwSize = sizeof(pe);
    if (Process32FirstW(snap, &pe)) {
        do {
            if (_wcsicmp(pe.szExeFile, L"javaw.exe") != 0 && _wcsicmp(pe.szExeFile, L"java.exe") != 0)
                continue;
            HANDLE hm = CreateToolhelp32Snapshot(TH32CS_SNAPMODULE | TH32CS_SNAPMODULE32, pe.th32ProcessID);
            if (hm == INVALID_HANDLE_VALUE) continue;
            MODULEENTRY32W me;
            memset(&me, 0, sizeof(me));
            me.dwSize = sizeof(me);
            if (Module32FirstW(hm, &me)) {
                do {
                    std::wstring name = me.szModule;
                    if (name.find(L"TwinProxy") != std::wstring::npos) {
                        char nb[64] = {0};
                        WideCharToMultiByte(CP_UTF8, 0, pe.szExeFile, -1, nb, sizeof(nb) - 1, NULL, NULL);
                        char buf[160];
                        snprintf(buf, sizeof(buf), "%s pid=%lu", nb, (unsigned long)pe.th32ProcessID);
                        list.push_back(buf);
                        break;
                    }
                } while (Module32NextW(hm, &me));
            }
            CloseHandle(hm);
        } while (Process32NextW(snap, &pe));
    }
    CloseHandle(snap);
    return list;
}

static long long ExeUptimeSec() {
    FILETIME c, e, k, u, nowFt;
    if (!GetProcessTimes(GetCurrentProcess(), &c, &e, &k, &u)) return -1;
    // 退出时间对着运行中的进程恒为 0，要用系统当前时间减创建时间
    GetSystemTimeAsFileTime(&nowFt);
    ULARGE_INTEGER a, b;
    a.LowPart = c.dwLowDateTime; a.HighPart = c.dwHighDateTime;
    b.LowPart = nowFt.dwLowDateTime; b.HighPart = nowFt.dwHighDateTime;
    if (b.QuadPart <= a.QuadPart) return 0;
    return (long long)((b.QuadPart - a.QuadPart) / 10000000ULL);
}

// 把 /api/log 的 JSON 取一个字符串字段出来（顺便解掉 JsonEscape 的转义）
static std::string JsonField(const std::string& s, const char* key) {
    std::string pat = std::string("\"") + key + "\":\"";
    size_t p = s.find(pat);
    if (p == std::string::npos) return std::string();
    p += pat.size();
    std::string out;
    while (p < s.size() && s[p] != '"') {
        if (s[p] == '\\' && p + 1 < s.size()) {
            char c = s[p + 1];
            if (c == 'n') out += '\n';
            else if (c == 't') out += '\t';
            else out += c;
            p += 2;
        } else {
            out += s[p++];
        }
    }
    return out;
}

static std::wstring Utf8ToWide(const std::string& s) {
    if (s.empty()) return std::wstring();
    int n = MultiByteToWideChar(CP_UTF8, 0, s.c_str(), (int)s.size(), NULL, 0);
    if (n <= 0) return std::wstring();
    std::wstring w((size_t)n, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.c_str(), (int)s.size(), &w[0], n);
    return w;
}

// v1.2.1.9: 报告名带中文，窄字符 ofstream 会把 UTF-8 文件名按当前 ANSI 代码页（GBK）
// 解释，落盘变成「璇婃柇鎶ュ憡_20261206_092036.txt」，而面板回报的路径是对的 ,
// 按路径找不到文件。改用宽字符 API 写盘（顺带保证 UTF-8 BOM）。
static bool WriteTextFileW(const std::wstring& path, const std::string& data) {
    HANDLE h = CreateFileW(path.c_str(), GENERIC_WRITE, 0, NULL, CREATE_ALWAYS,
                           FILE_ATTRIBUTE_NORMAL, NULL);
    if (h == INVALID_HANDLE_VALUE) return false;
    const unsigned char bom[3] = { 0xEF, 0xBB, 0xBF };
    DWORD wr = 0;
    bool ok = (WriteFile(h, bom, 3, &wr, NULL) != FALSE);
    size_t off = 0;
    while (ok && off < data.size()) {
        DWORD chunk = (DWORD)((data.size() - off) > 0x100000 ? 0x100000 : (data.size() - off));
        ok = (WriteFile(h, data.data() + off, chunk, &wr, NULL) != FALSE) && wr > 0;
        off += wr;
    }
    CloseHandle(h);
    return ok;
}

static std::string BuildDiagReport(bool save) {
    std::string text;
    std::vector<std::string> fails, warns;
    char line[1024];

    time_t now = time(NULL);
    struct tm tmv;
    localtime_s(&tmv, &now);
    char nowStr[64], stamp[64];
    strftime(nowStr, sizeof(nowStr), "%Y-%m-%d %H:%M:%S", &tmv);
    strftime(stamp, sizeof(stamp), "诊断报告_%Y%m%d_%H%M%S.txt", &tmv);

    text += "TwinProxy 诊断报告\n";
    text += std::string("生成时间：") + nowStr + "\n";
    snprintf(line, sizeof(line), "EXE 进程：pid=%lu，已运行 %lld 秒\n",
             (unsigned long)GetCurrentProcessId(), ExeUptimeSec());
    text += line;
    text += "判定标准：注入/25565/日志三处任一 FAIL 即判 FAIL，仅提示则 WARN\n\n";

    // 1. 注入
    std::vector<std::string> inj = InjectedJavaList();
    if (!inj.empty()) {
        text += "[OK]   DLL 已注入：";
        for (size_t i = 0; i < inj.size(); ++i) {
            if (i) text += "，";
            text += inj[i];
        }
        text += "\n";
    } else {
        text += "[FAIL] DLL 未注入任何 java 进程 , A 端没被接管，B 必然连不上\n";
        fails.push_back("DLL 未注入任何 Java 进程（先在注入器里对 A 端点注入）");
    }

    // 2. 25565 SLP
    DiagSlp slp = ProbeStatusPort();
    text += std::string(slp.answered ? "[OK]   " : "[FAIL] ") + slp.detail + "\n";
    if (!slp.answered) fails.push_back(slp.detail);

    // 3. 链路四态（同 /api/log，避免两套判定打架）
    std::string st = BuildLogJsonExe();
    std::string sA = JsonField(st, "stateA");
    std::string sB = JsonField(st, "stateB");
    std::string sP = JsonField(st, "stateProxy");
    std::string sC = JsonField(st, "stateClaim");
    std::string sE = JsonField(st, "lastErr");
    snprintf(line, sizeof(line), "A 端：%s   B 端：%s   代理：%s   控制权：%s\n",
             sA.empty() ? "未知" : sA.c_str(), sB.empty() ? "未知" : sB.c_str(),
             sP.empty() ? "未知" : sP.c_str(), sC.empty() ? "未知" : sC.c_str());
    text += line;
    if (sB == "已断开") {
        warns.push_back("B 端连接过又断了（看 B 端日志最后一段断开原因）");
    } else if (sB == "等待中") {
        warns.push_back("B 端还没连上 127.0.0.1:25565");
    } else if (sB == "未连接") {
        warns.push_back("B 端没有连接记录（A 未注入或从未加入服务器）");
    }

    // 4. 日志新鲜度
    std::string dllLog = DllLogPath();
    std::string modLog = ModLogPath();
    long long ageD = FileAgeSec(dllLog);
    long long ageM = FileAgeSec(modLog);
    snprintf(line, sizeof(line), "DLL 日志：%s 前更新  %s\n",
             ageD < 0 ? "不存在" : (std::to_string(ageD) + " 秒").c_str(), dllLog.c_str());
    text += line;
    snprintf(line, sizeof(line), "Mod 日志：%s 前更新  %s\n",
             ageM < 0 ? "不存在" : (std::to_string(ageM) + " 秒").c_str(), modLog.c_str());
    text += line;
    if (ageD < 0) warns.push_back("DLL 日志不存在（DLL 一次都没成功加载过）");
    else if (ageD > 600) warns.push_back("DLL 日志超过 10 分钟没更新（A 端可能已退出）");

    // 5. 最近错误
    if (!sE.empty()) {
        text += std::string("最近错误：") + sE + "\n";
        if (sE.find("NoSuchMethodError") != std::string::npos ||
            sE.find("NoClassDefFoundError") != std::string::npos) {
            fails.push_back("最近错误含类/方法缺失（jar 混版，同一路径下并存放了不同版本）");
        } else {
            warns.push_back("日志里有错误行，见「最近错误」");
        }
    } else {
        text += "最近错误：无\n";
    }

    // 6. 结论
    std::string verdict = fails.empty() ? (warns.empty() ? "PASS" : "WARN") : "FAIL";
    text += "\n";
    if (!fails.empty()) {
        text += "阻断项：\n";
        for (size_t i = 0; i < fails.size(); ++i) text += "  ! " + fails[i] + "\n";
    }
    if (!warns.empty()) {
        text += "提示项：\n";
        for (size_t i = 0; i < warns.size(); ++i) text += "  - " + warns[i] + "\n";
    }
    text += std::string("结论：") + verdict;
    if (verdict == "PASS") text += " , 注入、25565、B 链路三项都通，可以进服";
    else if (verdict == "WARN") text += " , 链路能走，但有需要留意的地方";
    else text += " , 有阻断项，列表必然显示无法连接";
    text += "\n";

    // 7. 落盘（宽字符路径 + UTF-8 BOM，防中文名被 ANSI 误读成乱码）
    std::string saved;
    if (save) {
        std::string root = DumpProjectRoot();
        if (!root.empty()) {
            std::string dir = root + "\\logs";
            CreateDirectoryW(Utf8ToWide(dir).c_str(), NULL);
            saved = dir + "\\" + stamp;
            if (!WriteTextFileW(Utf8ToWide(saved), text)) saved.clear();
        }
    }

    std::string et, es;
    JsonEscape(et, text);
    JsonEscape(es, saved);
    return "{\"verdict\":\"" + verdict + "\",\"saved\":\"" + es + "\",\"text\":\"" + et + "\"}";
}

// 诊断改为后台跑：ProbeStatusPort 有连接/读超时，放在 accept 线程里会把其它请求全堵住，
// 页面 300ms 轮询随即失败并显示"连不上注入器"
namespace {
std::mutex g_diagMu;
std::string g_diagJson;
bool g_diagRunning = false;
}

static std::string DiagKick(bool save, bool poll) {
    std::lock_guard<std::mutex> lk(g_diagMu);
    if (!poll && !g_diagRunning) {
        g_diagRunning = true;
        std::thread([save] {
            std::string out;
            try {
                out = BuildDiagReport(save);
            } catch (...) {
                out = "{\"verdict\":\"FAIL\",\"saved\":\"\",\"text\":\"诊断执行异常\"}";
            }
            std::lock_guard<std::mutex> lk2(g_diagMu);
            g_diagJson = out;
            g_diagRunning = false;
        }).detach();
        return "{\"running\":true}";
    }
    if (g_diagRunning) return "{\"running\":true}";
    if (g_diagJson.empty()) return "{\"running\":true}";
    return g_diagJson;
}

// HTTP 服务
namespace {

std::atomic<bool> g_webRunning{false};
std::thread g_webThread;
SOCKET g_webListen = INVALID_SOCKET;

void SendResponse(SOCKET client, const std::string& body, const std::string& contentType) {
    std::ostringstream header;
    // v1.2.0.2: 必须禁用缓存。面板 HTML 是编进 EXE 的常量，浏览器一旦按 URL
    header << "HTTP/1.1 200 OK\r\n"
           << "Content-Type: " << contentType << "\r\n"
           << "Content-Length: " << body.size() << "\r\n"
           << "Cache-Control: no-store, no-cache, must-revalidate, max-age=0\r\n"
           << "Pragma: no-cache\r\n"
           << "Expires: 0\r\n"
           << "Access-Control-Allow-Origin: *\r\n"
           << "Connection: close\r\n\r\n";
    std::string resp = header.str() + body;
    // v1.1.9.3: 原来只调一次 send。日志 JSON 最大 400KB，而 TCP 发送缓冲通常只有几十 KB，
    // 单次 send 只会写进去一部分，剩下的字节留在用户态缓冲里随 closesocket 丢掉,
    // 表现就是面板偶发"日志只显示一半 / JSON 解析失败"。改成循环发完。
    size_t off = 0;
    while (off < resp.size()) {
        int n = send(client, resp.c_str() + off, (int)(resp.size() - off), 0);
        if (n <= 0) break;  // 对端断开或超时：剩余字节放弃，避免死循环
        off += (size_t)n;
    }
}

void WebServerLoopExe() {
    WSADATA wsa;
    WSAStartup(MAKEWORD(2, 2), &wsa);
    g_webListen = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    sockaddr_in addr;
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = inet_addr("127.0.0.1");
    addr.sin_port = htons(60215);
    if (bind(g_webListen, (sockaddr*)&addr, sizeof(addr)) == SOCKET_ERROR) {
        closesocket(g_webListen);
        g_webListen = INVALID_SOCKET;
        WSACleanup();
        g_webRunning.store(false);
        if (g_webThread.joinable()) g_webThread.detach();  // 本线程自身 detach，回收句柄，防再次 Start 时 terminate
        return;   // 端口被占（例如 DLL 面板已在跑）：不双开
    }
    listen(g_webListen, 5);
    ShellExecuteW(NULL, L"open", L"http://127.0.0.1:60215", NULL, NULL, SW_SHOWNORMAL);
    while (g_webRunning.load()) {
        sockaddr_in clientAddr;
        int clientLen = sizeof(clientAddr);
        SOCKET client = accept(g_webListen, (sockaddr*)&clientAddr, &clientLen);
        if (client == INVALID_SOCKET) {
            Sleep(10);
            continue;
        }
        // v1.1.9.3: 收/发都加超时。原来 recv 阻塞且无超时，一个只连不发（或半开）的
        // 连接就把这个单线程 accept 循环钉死；配合 gui.cpp 的 WM_DESTROY → StopWebPanelExe()
        // join，会把整个注入器卡在关不掉的状态。send 同理（对端不读时大响应会阻塞）。
        DWORD rcvTo = 3000, sndTo = 5000;
        setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, (const char*)&rcvTo, sizeof(rcvTo));
        setsockopt(client, SOL_SOCKET, SO_SNDTIMEO, (const char*)&sndTo, sizeof(sndTo));
        char buf[4096] = {0};
        int n = recv(client, buf, sizeof(buf) - 1, 0);
        if (n > 0) {
            std::string req(buf, n);
            if (req.find(TPSD(0xE0,0x83,0xB1,0x24,0x0C,0x23,0x11,0xE9,0xB0,0xD2,0xB2,0x9B)) == 0) {
                SendResponse(client, BuildLogJsonExe(), "application/json");
            } else if (req.find(TPSD(0xE0,0x83,0xB1,0x24,0x0C,0x23,0x11,0xE9,0xB0,0xD3,0xB2,0x98,0x77,0x55,0x3E)) == 0) {
                std::vector<std::string> modLines = ReadTailLines(ModLogPath(), 200, 100 * 1024);
                // v1.1.5.5: paths.ini 的 project_root 在不同版本里被写成过
                if (modLines.empty()) {
                    std::string p = ModLogPath();
                    size_t pos = p.find("\\TwinProxy\\logs\\");
                    if (pos != std::string::npos) {
                        std::string alt = p.substr(0, pos) + TPSD(0xFB,0xAA,0x8A,0x63,0x50,0x1E,0x35,0xF7,0xF6,0xD0,0x8D,0x8E,0x74,0x42,0x20,0x28,0xF6,0xC2,0xB6,0x9C,0x3D,0x5E,0x3E,0x17);
                        modLines = ReadTailLines(alt, 200, 100 * 1024);
                    }
                }
                std::string body = "[";
                for (size_t i = 0; i < modLines.size(); ++i) {
                    if (i) body += ",";
                    body += "\"";
                    std::string esc;
                    JsonEscape(esc, modLines[i]);
                    body += esc;
                    body += "\"";
                }
                body += "]";
                SendResponse(client, body, "application/json");
            } else if (req.find(TPSD(0xE0,0x83,0xB1,0x24,0x0C,0x23,0x11,0xE9,0xB0,0xDA,0xA8,0x91,0x6B)) == 0) {
                SendResponse(client, DumpStatusJson(req.find("arm=1") != std::string::npos),
                             "application/json");
            } else if (req.find(TPSD(0xE0,0x83,0xB1,0x24,0x0C,0x23,0x11,0xE9,0xB0,0xDA,0xB4,0x9D,0x7C)) == 0) {
                // 后台跑诊断，立即返回；页面用 poll=1 取结果
                bool poll = req.find("poll=1") != std::string::npos;
                bool save = req.find("save=1") != std::string::npos;
                SendResponse(client, DiagKick(save, poll),
                             "application/json; charset=utf-8");
            } else if (req.find(TPSD(0xE0,0x83,0xB1,0x24,0x0C)) == 0) {
                SendResponse(client, HtmlPage(), "text/html; charset=utf-8");
            } else {
                SendResponse(client, "ok", "text/plain");
            }
        }
        closesocket(client);
    }
    closesocket(g_webListen);
    g_webListen = INVALID_SOCKET;
    WSACleanup();
}

} // namespace

// 对外接口（gui.cpp 调用）
void StartWebPanelExe(void) {
    if (g_webRunning.load()) return;
    g_webRunning.store(true);
    g_webThread = std::thread(WebServerLoopExe);
}

void StopWebPanelExe(void) {
    g_webRunning.store(false);
    if (g_webListen != INVALID_SOCKET) {
        closesocket(g_webListen);
        g_webListen = INVALID_SOCKET;
    }
    if (g_webThread.joinable()) g_webThread.join();
}
