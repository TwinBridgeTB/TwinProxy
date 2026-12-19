// TwinProxy.exe - GUI 注入器 (WinMain)。双击即用。
#include <windows.h>
#include <tlhelp32.h>
#include <psapi.h>   // v1.2.0.1: GetProcessMemoryInfo / EmptyWorkingSet（释放内存统计）
#include <stdio.h>
#include <string.h>
#include <wchar.h>
#include <math.h>
#include <dwmapi.h>
#include "anti_debug.h"   // v1.2.2.8: 入口反调试自检

// Shared logic from cli.cpp.
BOOL DoInject(DWORD dwProcessId, const char* cpDllFile,
              char* outMessage, int maxLen);
BOOL is_java_process(DWORD pid);
BOOL is_java_exe(const char* name);     // v1.1.7.2: 与 cli.cpp 共用，列表筛选不再重复写 _stricmp
BOOL title_is_a(const wchar_t* title);  // v1.1.7.2: 原 gui.cpp 自带的拷贝已删，统一用 cli.cpp 实现
DWORD find_a_process(void);
// v1.0.8.6: 把项目根目录写入 %APPDATA%\TwinProxy\paths.ini（供反射 DLL 定位日志目录）
void WritePathsIni(void);
// v1.0.8.6: 启动自动清理,回收缓存/旧日志/旧版本残留（保留 FenXiTemp）
void CleanupOnStartup(void);
// v1.1.0.5: 启动自动生成默认 TwinProxy.json（若不存在）
void EnsureDefaultConfig(void);
// v1.0.8.9: 内嵌 Web 监控面板（EXE 启动即监听 127.0.0.1:60215 并自动打开浏览器）
void StartWebPanelExe(void);
void StopWebPanelExe(void);

// v1.0.8.6: Windows 11 亚克力玻璃背景（backdrop 模式：内容不透明、空白区磨砂）。
// Win10 没有 backdrop API,旧 ACCENT_ENABLE_ACRYLICBLURBEHIND 会把整窗模糊半透明、
// 文字发虚，故 Win10 一律不启用（自动回到不透明深色渐变，文字清晰）。
static BOOL g_acrylic = FALSE;
static void EnableAcrylic(HWND hwnd) {
    g_acrylic = FALSE;
    // Win11 22000+: DWMWA_SYSTEMBACKDROP_TYPE = 38, DWMSBT_TRANSIENTWINDOW = 3 (Acrylic 半透明磨砂)
    DWORD bd = 3;
    if (SUCCEEDED(DwmSetWindowAttribute(hwnd, 38, &bd, sizeof(bd)))) {
        g_acrylic = TRUE;
    }
    // 失败（Win10 / 老版本）→ 不启用，保持不透明深色渐变
}

// v1.2.0.1: 释放内存重写。旧实现的三个毛病：
static bool IsCoreSystemProcess(const wchar_t* name) {
    static const wchar_t* kCore[] = {
        L"System", L"Registry", L"Memory Compression", L"MemCompression",
        L"smss.exe", L"csrss.exe", L"wininit.exe", L"winlogon.exe",
        L"services.exe", L"lsass.exe", L"lsm.exe", L"audiodg.exe",
        nullptr
    };
    if (!name || !name[0]) return true;
    for (int i = 0; kCore[i]; ++i)
        if (_wcsicmp(name, kCore[i]) == 0) return true;
    return false;
}

// 返回真实回收的工作集字节数
double OptimizeAllMemory() {
    double freedBytes = 0.0;

    HANDLE hSnapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (hSnapshot == INVALID_HANDLE_VALUE) return 0.0;

    PROCESSENTRY32W pe;
    pe.dwSize = sizeof(pe);

    if (Process32FirstW(hSnapshot, &pe)) {
        do {
            if (pe.th32ProcessID == 0 || pe.th32ProcessID == 4) continue;
            if (IsCoreSystemProcess(pe.szExeFile)) continue;

            HANDLE hProcess = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_SET_QUOTA,
                                          FALSE, pe.th32ProcessID);
            if (!hProcess) continue;

            PROCESS_MEMORY_COUNTERS_EX pmc;
            SIZE_T before = 0, after = 0;

            ZeroMemory(&pmc, sizeof(pmc));
            pmc.cb = sizeof(pmc);
            if (GetProcessMemoryInfo(hProcess, (PROCESS_MEMORY_COUNTERS*)&pmc, sizeof(pmc)))
                before = pmc.WorkingSetSize;

            // EmptyWorkingSet 语义最明确；有些进程只吃 SetProcessWorkingSetSize，两个都试。
            if (!EmptyWorkingSet(hProcess))
                SetProcessWorkingSetSize(hProcess, (SIZE_T)-1, (SIZE_T)-1);

            ZeroMemory(&pmc, sizeof(pmc));
            pmc.cb = sizeof(pmc);
            if (GetProcessMemoryInfo(hProcess, (PROCESS_MEMORY_COUNTERS*)&pmc, sizeof(pmc)))
                after = pmc.WorkingSetSize;

            if (before > after) freedBytes += (double)(before - after);

            CloseHandle(hProcess);
        } while (Process32NextW(hSnapshot, &pe));
    }

    CloseHandle(hSnapshot);
    return freedBytes;
}
BOOL write_embedded_dll(char* outPath, int cap);
BOOL wait_for_proxy_listener(DWORD pid);
int  a_process_candidate_count(void);
// v1.0.9.1: 基岩版注入已移除（原代码完整备份于 TwinProxy-基岩版备份 zip）

#define IDC_LIST     1001
#define IDC_INJECT   1002
#define IDC_REFRESH  1003
#define IDC_EJECT    1004  // v1.0.6.3: 卸载注入按钮
#define IDC_STATUS   1008  // v1.0.7.0: 修复重复 ID（原来和 EJECT 都是 1004）
#define IDC_VER      1005
#define IDC_TITLE    1006
#define IDC_OPTIMIZE 1009  // v1.0.7.0: 释放内存按钮

#define LIST_ITEM_H  44          // 列表项高度（含行间距，圆角更明显）
#define MIN_W 560
#define MIN_H 500

// TwinProxy 品牌配色（蓝色渐变背景 + 青蓝/紫红点缀）
static const COLORREF C_BG_TOP   = RGB(0x07, 0x10, 0x28);   // 顶部深蓝
static const COLORREF C_BG_BOT   = RGB(0x4E, 0x8F, 0xC9);   // 底部浅蓝
static const COLORREF C_BG_GLOW  = RGB(0x14, 0x24, 0x48);   // 标题区微光带
static const COLORREF C_PANEL    = RGB(0x0D, 0x19, 0x33);  // 列表面板（深蓝）
static const COLORREF C_PANEL_EDGE = RGB(0x24, 0x3A, 0x66);
static const COLORREF C_ROW_HOVER  = RGB(0x18, 0x2C, 0x4E);
static const COLORREF C_ROW_SEL_TOP= RGB(0x14, 0x3A, 0x66);
static const COLORREF C_ROW_SEL_BOT= RGB(0x1E, 0x2E, 0x5A);
static const COLORREF C_TEXT     = RGB(0xE6, 0xEC, 0xF4);
static const COLORREF C_TEXT_DIM = RGB(0x9A, 0xAB, 0xC0);
static const COLORREF C_TEXT_DARK= RGB(0x0E, 0x20, 0x3C);   // 浅蓝底上的深色文字
static const COLORREF C_TEXT_FAINT = RGB(0x4A, 0x5E, 0x7A);
static const COLORREF C_CYAN     = RGB(0x2B, 0xE3, 0xFA);
static const COLORREF C_CYAN_D   = RGB(0x0E, 0x86, 0xC7);
static const COLORREF C_BLUE     = RGB(0x3B, 0x82, 0xF6);
static const COLORREF C_BLUE_HI  = RGB(0x5A, 0x9A, 0xFF);
static const COLORREF C_PURPLE   = RGB(0xB0, 0x66, 0xFF);
static const COLORREF C_PURPLE_D = RGB(0x7C, 0x2D, 0xE8);
static const COLORREF C_PURPLE_HI= RGB(0xC6, 0x8A, 0xFF);
static const COLORREF C_GREEN    = RGB(0x34, 0xD3, 0x99);
static const COLORREF C_BORDER   = RGB(0x2E, 0x3E, 0x60);

// 背景呼吸动画：中间色带在深蓝↔浅蓝之间缓慢流动
static double g_animPhase = 0.0;
static const UINT_PTR ANIM_TIMER_ID = 1;
static const UINT_PTR LIST_TIMER_ID = 2;   // v1.0.5.2: 进程列表自动刷新（2s）

static COLORREF LerpColor(COLORREF a, COLORREF b, double t) {
    if (t < 0.0) t = 0.0;
    if (t > 1.0) t = 1.0;
    return RGB((int)(GetRValue(a) + (GetRValue(b) - GetRValue(a)) * t),
               (int)(GetGValue(a) + (GetGValue(b) - GetGValue(a)) * t),
               (int)(GetBValue(a) + (GetBValue(b) - GetBValue(a)) * t));
}

static HBRUSH g_brushPanel = NULL;
static HBRUSH g_brushStatus = NULL;
static HBRUSH g_brushTitle = NULL;   // 标题区静态文本背景刷（防叠字）
static HFONT  g_font = NULL;        // UI 常规
static HFONT  g_titleFont = NULL;   // 大标题
static HFONT  g_smallFont = NULL;   // 副标题/版本
static WNDPROC g_origListProc = NULL;
static HWND   g_hTitle = NULL;
static BOOL   g_tracking = FALSE;
static BOOL   g_hoverInject = FALSE;
static BOOL   g_hoverRefresh = FALSE;
static BOOL   g_hoverEject = FALSE;  // v1.0.6.3: 卸载按钮 hover
static BOOL   g_hoverOptimize = FALSE;  // v1.0.7.0: 释放内存按钮 hover
static HWND   g_hMain = NULL;           // v1.2.7.4: 卸载回执线程要往主窗口投消息
#define WM_APP_EJECT_DONE (WM_APP + 10)
static int    g_hoverRow = -1;

// 列表数据（自绘用）。kind: 0=A(网易 Java 1.21.8) 1=B(其他 java)
struct ListItem { DWORD pid; wchar_t title[512]; int kind; };
static ListItem g_items[256];
static int g_itemCount = 0;

// v1.1.7.2 简化: title_is_a 已移到 cli.cpp（唯一实现），此处不再保留拷贝。

static void SetStatusText(HWND status, const wchar_t* text) {
    if (!status) return;
    RECT rc;
    GetClientRect(status, &rc);
    int maxW = (rc.right > 48) ? (rc.right - 8) : 48;
    HDC dc = GetDC(status);
    if (!g_brushStatus) g_brushStatus = CreateSolidBrush(C_BG_BOT);
    FillRect(dc, &rc, g_brushStatus);
    SetBkMode(dc, TRANSPARENT);
    SetTextColor(dc, C_TEXT_DARK);
    HFONT oldF = (HFONT)SelectObject(dc, g_font);
    // v1.0.8.6: 局部缓冲（原来 static 全局缓冲被注入线程/UI 线程并发写，有数据竞争）；
    // 同时修正原 wcscpy_s(buf, 2052, out) 越界（buf 只有 2048）。
    wchar_t buf[2048];
    wcscpy_s(buf, 2048, text);
    SIZE sz;
    GetTextExtentPoint32W(dc, buf, (int)wcslen(buf), &sz);
    if (sz.cx > maxW) {
        while (sz.cx > maxW && wcslen(buf) > 4) {
            buf[wcslen(buf) - 1] = 0;
            GetTextExtentPoint32W(dc, buf, (int)wcslen(buf), &sz);
        }
        wchar_t out[2052];
        wcscpy_s(out, 2052, L"...");
        wcscat_s(out, 2052, buf);
        wcscpy_s(buf, 2048, out);
    }
    DrawTextW(dc, buf, -1, &rc, DT_LEFT | DT_VCENTER | DT_SINGLELINE);
    SelectObject(dc, oldF);
    ReleaseDC(status, dc);
}

// v1.2.7.4: 卸载回执。DLL 卸载后 TwinProxy_Uninstall_<pid> 命名事件随之消失，
// 拿它当判据：5 秒内消失即卸载完成。
static DWORD WINAPI EjectWaitProc(LPVOID param) {
    DWORD pid = (DWORD)(ULONG_PTR)param;
    wchar_t name[96];
    swprintf(name, 96, L"TwinProxy_Uninstall_%lu", pid);
    for (int i = 0; i < 50; ++i) {
        Sleep(100);
        HANDLE h = OpenEventW(EVENT_MODIFY_STATE, FALSE, name);
        if (h) { CloseHandle(h); continue; }
        if (GetLastError() == ERROR_FILE_NOT_FOUND) {
            if (g_hMain) PostMessageW(g_hMain, WM_APP_EJECT_DONE, (WPARAM)pid, 1);
            return 0;
        }
    }
    if (g_hMain) PostMessageW(g_hMain, WM_APP_EJECT_DONE, (WPARAM)pid, 0);
    return 0;
}

static void RefreshProcessList(HWND list) {    // v1.0.5.2: 自动刷新时保留用户当前选中的进程（按 PID 找回重选）。
    DWORD selPid = 0;
    int selIdx = (int)SendMessageW(list, LB_GETCURSEL, 0, 0);
    if (selIdx != LB_ERR)
        selPid = (DWORD)SendMessageW(list, LB_GETITEMDATA, selIdx, 0);
    SendMessageW(list, LB_RESETCONTENT, 0, 0);
    g_itemCount = 0;
    HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snapshot == INVALID_HANDLE_VALUE) return;

    PROCESSENTRY32 entry;
    ZeroMemory(&entry, sizeof(entry));
    entry.dwSize = sizeof(entry);

    if (Process32First(snapshot, &entry)) {
        do {
            int kind = -1;
            if (is_java_exe(entry.szExeFile)) {
                kind = 1;   // B（默认），标题匹配 1.21.8/NeoForge 再降为 A
            }
            if (kind < 0) continue;

            DWORD pid = entry.th32ProcessID;
            wchar_t title[512] = {0};
            struct Ctx { DWORD pid; wchar_t title[512]; } ctx = {pid, {0}};
            EnumWindows([](HWND w, LPARAM p) -> BOOL {
                Ctx* c = (Ctx*)p;
                if (!IsWindowVisible(w)) return TRUE;
                DWORD wid = 0;
                GetWindowThreadProcessId(w, &wid);
                if (wid != c->pid) return TRUE;
                GetWindowTextW(w, c->title, 512);
                return FALSE;
            }, (LPARAM)&ctx);

            if (g_itemCount >= 256) break;
            ListItem* it = &g_items[g_itemCount];
            it->pid = pid;
            wcscpy_s(it->title, 512, ctx.title[0] ? ctx.title : L"(无窗口)");
            it->kind = (kind == 1 && ctx.title[0] && title_is_a(ctx.title)) ? 0 : kind;
            LRESULT n = SendMessageW(list, LB_ADDSTRING, 0, (LPARAM)L"");
            if (n != LB_ERR) {
                SendMessageW(list, LB_SETITEMDATA, (WPARAM)n, (LPARAM)pid);
                ++g_itemCount;
            }
        } while (Process32Next(snapshot, &entry));
    }
    CloseHandle(snapshot);
    // v1.0.5.2: 自动刷新后按 PID 找回用户之前选中的进程，保持选中态不丢。
    if (selPid != 0) {
        for (int i = 0; i < g_itemCount; ++i) {
            if (g_items[i].pid == selPid) {
                SendMessageW(list, LB_SETCURSEL, i, 0);
                break;
            }
        }
    }
    SendMessageW(list, LB_SETTOPINDEX, 0, 0);
    // v1.0.3.6: 强制整客户区擦背景重绘,清除移走/缩短行的残留文字
    InvalidateRect(list, NULL, TRUE);
}

static volatile LONG g_injecting = 0;

struct InjectJob {
    DWORD pid;
    HWND status;
};

static DWORD WINAPI RunInjectionThread(LPVOID param) {
    InjectJob* job = (InjectJob*)param;
    DWORD pid = job->pid;
    HWND status = job->status;
    delete job;

    char dll[MAX_PATH];
    wchar_t out[1024];
    if (!write_embedded_dll(dll, MAX_PATH)) {
        swprintf(out, 1024, L"提取内嵌 DLL 失败");
        SetStatusText(status, out);
        MessageBoxW(NULL, out, L"TwinProxy 注入器", MB_ICONERROR);
        InterlockedExchange(&g_injecting, 0);
        return 1;
    }

    char msg[1024];
    BOOL ok = DoInject(pid, dll, msg, (int)sizeof(msg));
    swprintf(out, 1024, L"PID %lu：%hs", pid, msg);
    SetStatusText(status, out);

    if (ok && wait_for_proxy_listener(pid)) {
        swprintf(out, 1024, L"注入成功：PID %lu 已在 25565 端口监听代理（局域网可连）。\n\n现在可以启动 B 客户端连接了。", pid);
        MessageBoxW(NULL, out, L"注入成功", MB_OK | MB_ICONINFORMATION);
    } else if (ok) {
        swprintf(out, 1024, L"注入已执行，但 30 秒内未检测到 25565 监听。\n%hs", msg);
        MessageBoxW(NULL, out, L"提示", MB_OK | MB_ICONWARNING);
    } else {
        // Error=1300 等权限类失败：提示管理员身份运行
        swprintf(out, 1024, L"注入失败：%hs\n\n若错误码为 1300（权限不足），请右键本程序选择“以管理员身份运行”后重试。", msg);
        MessageBoxW(NULL, out, L"注入失败", MB_OK | MB_ICONERROR);
    }
    InterlockedExchange(&g_injecting, 0);
    return 0;
}

static void RunInjection(DWORD pid, HWND status) {
    if (InterlockedCompareExchange(&g_injecting, 1, 0) != 0) {
        SetStatusText(status, L"注入进行中，请稍候…");
        return;
    }
    InjectJob* job = new InjectJob{ pid, status };
    HANDLE h = CreateThread(nullptr, 0, RunInjectionThread, job, 0, nullptr);
    if (!h) {
        delete job;
        InterlockedExchange(&g_injecting, 0);
        SetStatusText(status, L"无法创建注入线程。");
        return;
    }
    CloseHandle(h);
}

// 绘制工具
static void FillGradientRect(HDC dc, const RECT* rc, COLORREF top, COLORREF bot) {
    TRIVERTEX tv[2] = {
        { rc->left, rc->top,
          (USHORT)(GetRValue(top) * 257), (USHORT)(GetGValue(top) * 257), (USHORT)(GetBValue(top) * 257), 0 },
        { rc->right, rc->bottom,
          (USHORT)(GetRValue(bot) * 257), (USHORT)(GetGValue(bot) * 257), (USHORT)(GetBValue(bot) * 257), 0 },
    };
    GRADIENT_RECT gr = { 0, 1 };
    GradientFill(dc, tv, 2, &gr, 1, GRADIENT_FILL_RECT_V);
}

static void FillRoundRectGrad(HDC dc, const RECT* rc, int r, COLORREF top, COLORREF bot) {
    HRGN rgn = CreateRoundRectRgn(rc->left, rc->top, rc->right + 1, rc->bottom + 1, r, r);
    int saved = SaveDC(dc);
    SelectClipRgn(dc, rgn);
    FillGradientRect(dc, rc, top, bot);
    RestoreDC(dc, saved);
    DeleteObject(rgn);
}

static void DrawRoundBorder(HDC dc, const RECT* rc, int r, COLORREF color, int width) {
    HGDIOBJ oldPen = SelectObject(dc, CreatePen(PS_SOLID, width, color));
    HGDIOBJ oldBrush = SelectObject(dc, GetStockObject(NULL_BRUSH));
    RoundRect(dc, rc->left, rc->top, rc->right, rc->bottom, r, r);
    DeleteObject(SelectObject(dc, oldPen));
    SelectObject(dc, oldBrush);
}

// 按钮：整区先填父背景色（防圆角外露系统灰底）→ 渐变填充 + hover 光晕
static void DrawRoundButton(HDC dc, const RECT* rc, COLORREF fillTop, COLORREF fillBot,
                            const wchar_t* text, COLORREF txtColor, BOOL pressed, BOOL hover) {
    const int r = 10;
    // 1) 圆角外四角先填成父窗口底部背景色，否则 owner-draw 按钮露出系统灰底
    FillGradientRect(dc, rc, C_BG_BOT, C_BG_BOT);
    // 2) 光晕层：hover 时外扩 2px 的圆角描边
    if (hover) {
        RECT glow = { rc->left - 2, rc->top - 2, rc->right + 2, rc->bottom + 2 };
        HGDIOBJ oldPen = SelectObject(dc, CreatePen(PS_SOLID, 2, RGB(0x3D, 0x5A, 0x8C)));
        HGDIOBJ oldBrush = SelectObject(dc, GetStockObject(NULL_BRUSH));
        RoundRect(dc, glow.left, glow.top, glow.right, glow.bottom, r + 2, r + 2);
        DeleteObject(SelectObject(dc, oldPen));
        SelectObject(dc, oldBrush);
    }
    FillRoundRectGrad(dc, rc, r, pressed ? fillBot : fillTop, pressed ? fillTop : fillBot);
    // 高亮描边
    DrawRoundBorder(dc, rc, r, hover ? RGB(0x66, 0x9A, 0xCC) : C_BORDER, 1);
    // 文字
    SetBkMode(dc, TRANSPARENT);
    SetTextColor(dc, txtColor);
    HFONT oldF = (HFONT)SelectObject(dc, g_font);
    RECT tr = *rc;
    DrawTextW(dc, text, -1, &tr, DT_CENTER | DT_VCENTER | DT_SINGLELINE);
    SelectObject(dc, oldF);
}

// 自绘列表项：圆角行（上下留间隙）+ PID 徽章 + 类型点 + 标题
static void DrawListItem(HDC dc, const RECT* rc, int index, BOOL selected, BOOL hover) {
    if (index < 0 || index >= g_itemCount) return;
    const ListItem* it = &g_items[index];

    RECT row = *rc;
    row.left += 4; row.top += 3; row.right -= 4; row.bottom -= 5;
    // v1.0.3.6: 先整行平铺面板底色,清除行内任何残留文字，再画圆角渐变
    HBRUSH flat = CreateSolidBrush(C_PANEL);
    FillRect(dc, &row, flat);
    DeleteObject(flat);
    const int rowR = 10;
    if (selected) {
        FillRoundRectGrad(dc, &row, rowR, C_ROW_SEL_TOP, C_ROW_SEL_BOT);
        DrawRoundBorder(dc, &row, rowR, RGB(0x2E, 0x6A, 0x9C), 1);
    } else if (hover) {
        FillRoundRectGrad(dc, &row, rowR, RGB(0x1A, 0x35, 0x60), RGB(0x14, 0x28, 0x4A));
    } else {
        // v1.0.6.2: 渐变蓝主题应用到列表（从上到下深蓝→浅蓝）
        FillRoundRectGrad(dc, &row, rowR, RGB(0x0F, 0x1E, 0x3A), RGB(0x14, 0x26, 0x48));
    }

    // 类型圆点（A=青蓝实心，B=灰，C=琥珀）
    int dotX = row.left + 12;
    int dotY = row.top + (row.bottom - row.top) / 2;
    COLORREF dotColor = it->kind == 0 ? C_CYAN : C_TEXT_FAINT;
    HBRUSH dot = CreateSolidBrush(dotColor);
    HGDIOBJ oldB = SelectObject(dc, dot);
    Ellipse(dc, dotX - 4, dotY - 4, dotX + 4, dotY + 4);
    SelectObject(dc, oldB);
    DeleteObject(dot);

    SetBkMode(dc, TRANSPARENT);

    // PID（类型色，等宽感）
    wchar_t pidBuf[32];
    swprintf(pidBuf, 32, L"%lu", it->pid);
    HFONT oldF = (HFONT)SelectObject(dc, g_smallFont);
    SetTextColor(dc, dotColor);
    RECT pidRc = { row.left + 20, row.top, row.left + 88, row.bottom };
    DrawTextW(dc, pidBuf, -1, &pidRc, DT_LEFT | DT_VCENTER | DT_SINGLELINE);

    // 类型标签
    const wchar_t* tag = it->kind == 0 ? L"A · 网易 1.21.8" : L"B · 其他";
    COLORREF tagColor = it->kind == 0 ? C_GREEN : C_TEXT_FAINT;
    SetTextColor(dc, tagColor);
    RECT tagRc = { row.left + 92, row.top, row.left + 208, row.bottom };
    DrawTextW(dc, tag, -1, &tagRc, DT_LEFT | DT_VCENTER | DT_SINGLELINE);

    // 窗口标题（主文字，超出省略）
    SelectObject(dc, g_font);
    SetTextColor(dc, selected ? C_TEXT : (hover ? C_TEXT : RGB(0xC8, 0xD2, 0xE0)));
    RECT titleRc = { row.left + 212, row.top, row.right - 8, row.bottom };
    DrawTextW(dc, it->title, -1, &titleRc, DT_LEFT | DT_VCENTER | DT_SINGLELINE | DT_END_ELLIPSIS);
    SelectObject(dc, oldF);
}

// 列表子类化：接管背景擦除（圆角容器 + 边框）+ hover 重绘
static LRESULT CALLBACK ListSubclassProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    switch (msg) {
    case WM_ERASEBKGND: {
        HDC dc = (HDC)wp;
        RECT rc;
        GetClientRect(hwnd, &rc);
        // 圆角容器：外圈一圈 C_PANEL_EDGE 底 + 内圈 C_PANEL 面，形成 1px 边框
        FillRoundRectGrad(dc, &rc, 12, C_PANEL_EDGE, C_PANEL_EDGE);
        RECT inner = { rc.left + 1, rc.top + 1, rc.right - 1, rc.bottom - 1 };
        FillRoundRectGrad(dc, &inner, 11, C_PANEL, C_PANEL);
        return 1;
    }
    case WM_NCDESTROY:
        SetWindowLongPtrW(hwnd, GWLP_WNDPROC, (LONG_PTR)g_origListProc);
        break;
    }
    return CallWindowProcW(g_origListProc, hwnd, msg, wp, lp);
}

static LRESULT CALLBACK WndProc(HWND hwnd, UINT uMsg, WPARAM wParam, LPARAM lParam) {
    switch (uMsg) {
    case WM_CREATE: {
        // 微软雅黑字体（继承系统字号）+ 大标题/小字字体
        NONCLIENTMETRICSW ncm;
        ZeroMemory(&ncm, sizeof(ncm));
        ncm.cbSize = sizeof(ncm);
        if (SystemParametersInfoW(SPI_GETNONCLIENTMETRICS, sizeof(ncm), &ncm, 0)) {
            wcscpy_s(ncm.lfMessageFont.lfFaceName, LF_FACESIZE, L"Microsoft YaHei");
            g_font = CreateFontIndirectW(&ncm.lfMessageFont);
        }
        if (!g_font) g_font = (HFONT)GetStockObject(DEFAULT_GUI_FONT);

        LOGFONTW lf;
        GetObjectW(g_font, sizeof(lf), &lf);
        lf.lfHeight = -24;
        lf.lfWeight = FW_BOLD;
        g_titleFont = CreateFontIndirectW(&lf);
        lf.lfHeight = -13;
        lf.lfWeight = FW_NORMAL;
        g_smallFont = CreateFontIndirectW(&lf);

        if (!g_brushStatus) g_brushStatus = CreateSolidBrush(C_BG_BOT);
        if (!g_brushPanel) g_brushPanel = CreateSolidBrush(C_PANEL);
        if (!g_brushTitle) g_brushTitle = CreateSolidBrush(C_BG_GLOW);

        BOOL dark = TRUE;
        DwmSetWindowAttribute(hwnd, 20 /*DWMWA_USE_IMMERSIVE_DARK_MODE*/,
                              &dark, sizeof(dark));
        EnableAcrylic(hwnd);  // v1.0.8.6: 亚克力玻璃背景

        g_hTitle = CreateWindowW(L"STATIC", L"TwinProxy 我的世界端口包转发注入",
                                 WS_CHILD | WS_VISIBLE, 40, 10, MIN_W - 56, 30, hwnd, (HMENU)IDC_TITLE, NULL, NULL);
        HWND list = CreateWindowW(L"LISTBOX", L"",
                                  WS_CHILD | WS_VISIBLE | LBS_NOTIFY | WS_VSCROLL |
                                  LBS_OWNERDRAWFIXED | LBS_HASSTRINGS,
                                  16, 48, MIN_W - 32, MIN_H - 48 - 160, hwnd, (HMENU)IDC_LIST, NULL, NULL);
        SendMessageW(list, LB_SETITEMHEIGHT, 0, LIST_ITEM_H);
        // v1.0.8.6: 子控件创建时直接按 MIN_W/MIN_H 布局，避免首个 WM_SIZE 之前
        // “准备就绪”/版本号/四个按钮叠在窗口左上角(用户反馈的位置错位)。
        HWND status = CreateWindowW(L"STATIC", L"准备就绪。",
                                    WS_CHILD | WS_VISIBLE | SS_LEFTNOWORDWRAP, 16, MIN_H - 156, MIN_W - 32 - 220 - 16, 18,
                                    hwnd, (HMENU)IDC_STATUS, NULL, NULL);
        HWND ver = CreateWindowW(L"STATIC", L"v1.2.9.7 · TwinBridgeTB",
                                 WS_CHILD | WS_VISIBLE | SS_RIGHT, MIN_W - 220, MIN_H - 156, 204, 18,
                                 hwnd, (HMENU)IDC_VER, NULL, NULL);
        {   // 按钮初始坐标与 WM_SIZE 完全一致
            int btnW = 110 + 6 + 80 + 6 + 80 + 6 + 80;   // 368
            int x0 = (MIN_W - btnW) / 2;
            int by = MIN_H - 132;
            HWND btnInject = CreateWindowW(L"BUTTON", L"注入选中进程",
                                           WS_CHILD | WS_VISIBLE | BS_OWNERDRAW | BS_PUSHBUTTON, x0, by, 110, 40,
                                           hwnd, (HMENU)IDC_INJECT, NULL, NULL);
            HWND btnRefresh = CreateWindowW(L"BUTTON", L"刷新列表",
                                            WS_CHILD | WS_VISIBLE | BS_OWNERDRAW | BS_PUSHBUTTON, x0 + 116, by, 80, 40,
                                            hwnd, (HMENU)IDC_REFRESH, NULL, NULL);
            HWND btnEject = CreateWindowW(L"BUTTON", L"卸载注入",
                                           WS_CHILD | WS_VISIBLE | BS_OWNERDRAW | BS_PUSHBUTTON, x0 + 202, by, 80, 40,
                                           hwnd, (HMENU)IDC_EJECT, NULL, NULL);
            HWND btnOptimize = CreateWindowW(L"BUTTON", L"释放内存",
                                             WS_CHILD | WS_VISIBLE | BS_OWNERDRAW | BS_PUSHBUTTON, x0 + 288, by, 80, 40,
                                             hwnd, (HMENU)IDC_OPTIMIZE, NULL, NULL);
        }
        SendMessageW(g_hTitle, WM_SETFONT, (WPARAM)g_titleFont, TRUE);
        SendMessageW(list, WM_SETFONT, (WPARAM)g_font, TRUE);
        SendMessageW(status, WM_SETFONT, (WPARAM)g_font, TRUE);
        SendMessageW(ver, WM_SETFONT, (WPARAM)g_smallFont, TRUE);
        // v1.0.8.6: 按钮句柄在初始化块内为局部变量，这里统一按 ID 取回
        SendMessageW(GetDlgItem(hwnd, IDC_INJECT), WM_SETFONT, (WPARAM)g_font, TRUE);
        SendMessageW(GetDlgItem(hwnd, IDC_REFRESH), WM_SETFONT, (WPARAM)g_font, TRUE);
        SendMessageW(GetDlgItem(hwnd, IDC_EJECT), WM_SETFONT, (WPARAM)g_font, TRUE);
        SendMessageW(GetDlgItem(hwnd, IDC_OPTIMIZE), WM_SETFONT, (WPARAM)g_font, TRUE);
        RefreshProcessList(list);
        g_hMain = hwnd;   // v1.2.7.4: 卸载回执线程投消息用
        // 背景呼吸动画（20fps 色带流动）
        SetTimer(hwnd, ANIM_TIMER_ID, 50, NULL);
        // v1.0.5.2: 进程列表每 2 秒自动刷新（保留选中 PID）
        SetTimer(hwnd, LIST_TIMER_ID, 2000, NULL);
        break;
    }
    case WM_APP_EJECT_DONE: {
        // v1.2.7.4: wParam=pid, lParam=1 表示命名事件已消失（DLL 已卸载）
        HWND st = GetDlgItem(hwnd, IDC_STATUS);
        if (lParam) SetStatusText(st, L"DLL 卸载成功");
        else SetStatusText(st, L"卸载信号已发出，DLL 仍在运行，可再点一次卸载");
        break;
    }
    case WM_TIMER:
        if (wParam == LIST_TIMER_ID) {            // v1.0.5.2: 自动刷新进程列表（用户无需手动点刷新）
            RefreshProcessList(GetDlgItem(hwnd, IDC_LIST));
            break;
        }
        if (wParam == ANIM_TIMER_ID) {
            g_animPhase += 0.06;
            if (g_animPhase > 6.2832) g_animPhase -= 6.2832;
            // 只重画背景区域：排除所有可见子控件（列表/按钮/文字），避免反复重绘闪烁。
            RECT rc;
            GetClientRect(hwnd, &rc);
            HRGN full = CreateRectRgn(rc.left, rc.top, rc.right, rc.bottom);
            HRGN sub = CreateRectRgn(0, 0, 0, 0);
            struct SubInfo { HWND parent; HRGN sub; } si = { hwnd, sub };
            EnumChildWindows(hwnd, [](HWND child, LPARAM p) -> BOOL {
                SubInfo* info = (SubInfo*)p;
                if (!IsWindowVisible(child)) return TRUE;
                RECT r;
                GetWindowRect(child, &r);
                POINT pt = { r.left, r.top };
                ScreenToClient(info->parent, &pt);
                r.right = r.right - r.left + pt.x;
                r.bottom = r.bottom - r.top + pt.y;
                r.left = pt.x;
                r.top = pt.y;
                HRGN rg = CreateRectRgn(r.left, r.top, r.right, r.bottom);
                CombineRgn(info->sub, info->sub, rg, RGN_OR);
                DeleteObject(rg);
                return TRUE;
            }, (LPARAM)&si);
            // 品牌叠影方块（画在背景上）也排除，动画重绘不触碰它，避免图形闪烁
            {
                HRGN sq = CreateRectRgn(16, 16, 34, 34);
                CombineRgn(sub, sub, sq, RGN_OR);
                DeleteObject(sq);
            }
            HRGN bg = CreateRectRgn(0, 0, 0, 0);
            CombineRgn(bg, full, sub, RGN_DIFF);
            InvalidateRgn(hwnd, bg, TRUE);
            DeleteObject(bg);
            DeleteObject(sub);
            DeleteObject(full);
        }
        break;
    case WM_ERASEBKGND: {
        HDC dc = (HDC)wParam;
        RECT rc;
        GetClientRect(hwnd, &rc);
        if (!g_acrylic) {
            // 不透明模式（Win10 无亚克力 API）：恢复呼吸渐变（v1.0.3.0 视觉）
            int h = rc.bottom;
            double wave = 0.5 + 0.5 * sin(g_animPhase);
            COLORREF mix = LerpColor(C_BG_TOP, C_BG_BOT, 0.42 + 0.30 * wave);
            RECT half = { 0, 0, rc.right, h / 2 };
            FillGradientRect(dc, &half, C_BG_TOP, mix);
            half.top = h / 2; half.bottom = h;
            FillGradientRect(dc, &half, mix, C_BG_BOT);
        }
        // 两种模式都保留：标题区微光带 + 品牌叠影（亚克力模式下浮在磨砂背景上）
        {
            USHORT r0 = (USHORT)(GetRValue(C_BG_GLOW) * 257);
            USHORT g0 = (USHORT)(GetGValue(C_BG_GLOW) * 257);
            USHORT b0 = (USHORT)(GetBValue(C_BG_GLOW) * 257);
            TRIVERTEX tv[3] = {
                { 0, 0, r0, g0, b0, 0 },
                { rc.right, 0, r0, g0, b0, 0 },
                { rc.right, 58, (USHORT)(GetRValue(C_BG_TOP) * 257),
                  (USHORT)(GetGValue(C_BG_TOP) * 257), (USHORT)(GetBValue(C_BG_TOP) * 257), 0 },
            };
            GRADIENT_TRIANGLE gt = { 0, 1, 2 };
            GradientFill(dc, tv, 3, &gt, 1, GRADIENT_FILL_TRIANGLE);
        }
        // 品牌叠影方块（青蓝 + 紫红错位叠放）
        HBRUSH cb = CreateSolidBrush(C_CYAN);
        HBRUSH pb = CreateSolidBrush(C_PURPLE);
        RECT sq = { 16, 16, 28, 28 };
        HGDIOBJ oldB = SelectObject(dc, cb);
        FillRect(dc, &sq, cb);
        sq.left += 6; sq.top += 6; sq.right += 6; sq.bottom += 6;
        SelectObject(dc, pb);
        FillRect(dc, &sq, pb);
        SelectObject(dc, oldB);
        DeleteObject(cb);
        DeleteObject(pb);
        return 1;
    }
    case WM_CTLCOLORSTATIC: {
        HDC dc = (HDC)wParam;
        int ctl = GetDlgCtrlID((HWND)lParam);
        // v1.0.3.6: 返回实色刷而非 NULL_BRUSH,NULL_BRUSH 不擦控件背景，
        // 系统重绘时旧文字残留，新文字叠上形成叠字。
        if (ctl == IDC_STATUS) {
            SetTextColor(dc, C_TEXT_DARK);
            SetBkMode(dc, TRANSPARENT);
            if (!g_brushStatus) g_brushStatus = CreateSolidBrush(C_BG_BOT);
            return (LRESULT)g_brushStatus;
        }
        if (ctl == IDC_VER) {
            SetTextColor(dc, C_TEXT_FAINT);
            SetBkMode(dc, TRANSPARENT);
            if (!g_brushStatus) g_brushStatus = CreateSolidBrush(C_BG_BOT);
            return (LRESULT)g_brushStatus;
        }
        if (ctl == IDC_TITLE) {
            SetTextColor(dc, C_TEXT);
            SetBkMode(dc, TRANSPARENT);
            return (LRESULT)g_brushTitle;
        }
        SetTextColor(dc, C_TEXT);
        SetBkMode(dc, TRANSPARENT);
        if (!g_brushStatus) g_brushStatus = CreateSolidBrush(C_BG_BOT);
        return (LRESULT)g_brushStatus;
    }
    case WM_CTLCOLORLISTBOX: {
        HDC dc = (HDC)wParam;
        SetTextColor(dc, C_TEXT);
        SetBkColor(dc, C_PANEL);
        if (!g_brushPanel) g_brushPanel = CreateSolidBrush(C_PANEL);
        return (LRESULT)g_brushPanel;
    }
    case WM_DRAWITEM: {
        LPDRAWITEMSTRUCT dis = (LPDRAWITEMSTRUCT)lParam;
        if (dis->CtlType == ODT_BUTTON) {
            DWORD id = dis->CtlID;
            BOOL pressed = (dis->itemState & ODS_SELECTED) != 0;
            if (id == IDC_INJECT) {
                DrawRoundButton(dis->hDC, &dis->rcItem,
                                g_hoverInject ? C_CYAN : C_BLUE, C_CYAN_D,
                                L"注入选中进程", RGB(0x05, 0x14, 0x2A), pressed, g_hoverInject);
            } else if (id == IDC_REFRESH) {
                DrawRoundButton(dis->hDC, &dis->rcItem,
                                g_hoverRefresh ? C_PURPLE_HI : C_PURPLE_D, C_PURPLE_D,
                                L"刷新列表", RGB(0xFF, 0xFF, 0xFF), pressed, g_hoverRefresh);
            } else if (id == IDC_EJECT) {
                // v1.0.6.3: 卸载按钮（红色调）
                DrawRoundButton(dis->hDC, &dis->rcItem,
                                g_hoverEject ? RGB(0x8B, 0x3A, 0x3A) : RGB(0x6B, 0x2A, 0x2A), RGB(0x4B, 0x1A, 0x1A),
                                L"卸载注入", RGB(0xFF, 0xFF, 0xFF), pressed, g_hoverEject);
            } else if (id == IDC_OPTIMIZE) {
                // v1.0.7.0: 释放内存按钮（绿色调，与其它按钮统一自绘渐变）
                DrawRoundButton(dis->hDC, &dis->rcItem,
                                g_hoverOptimize ? RGB(0x2E, 0x8B, 0x57) : RGB(0x1F, 0x6B, 0x43), RGB(0x14, 0x4A, 0x2E),
                                L"释放内存", RGB(0xFF, 0xFF, 0xFF), pressed, g_hoverOptimize);
            }
            return 0;
        }
        if (dis->CtlType == ODT_LISTBOX && dis->CtlID == IDC_LIST) {
            BOOL sel = (dis->itemState & ODS_SELECTED) != 0;
            DrawListItem(dis->hDC, &dis->rcItem, (int)dis->itemID, sel,
                         (int)dis->itemID == g_hoverRow);
            return 0;
        }
        break;
    }
    case WM_SIZE: {
        if (wParam == SIZE_MINIMIZED) break;
        int w = LOWORD(lParam), h = HIWORD(lParam);
        if (w < 32 || h < 32) break;
        HWND list = GetDlgItem(hwnd, IDC_LIST);
        HWND status = GetDlgItem(hwnd, IDC_STATUS);
        HWND ver = GetDlgItem(hwnd, IDC_VER);
        HWND hInj = GetDlgItem(hwnd, IDC_INJECT);
        HWND hRef = GetDlgItem(hwnd, IDC_REFRESH);
        HWND hEj = GetDlgItem(hwnd, IDC_EJECT);
        HWND hOp = GetDlgItem(hwnd, IDC_OPTIMIZE);
        int listH = h - 48 - 160;             // 列表底到状态行顶部
        if (listH < 80) listH = 80;
        SetWindowPos(list, NULL, 16, 48, w - 32, listH, SWP_NOZORDER);
        if (g_hTitle)
            SetWindowPos(g_hTitle, NULL, 40, 10, w - 56, 30, SWP_NOZORDER);
        SetWindowPos(status, NULL, 16, h - 156, w - 32 - 220 - 16, 18, SWP_NOZORDER);
        SetWindowPos(ver, NULL, w - 220, h - 156, 204, 18, SWP_NOZORDER);
        // v1.0.7.0: 四个按钮并排（注入 + 刷新 + 卸载 + 释放内存）
        int btnW = 110 + 6 + 80 + 6 + 80 + 6 + 80;   // 368
        int x0 = (w - btnW) / 2;
        if (x0 < 16) x0 = 16;
        SetWindowPos(hInj, NULL, x0, h - 132, 110, 40, SWP_NOZORDER);
        SetWindowPos(hRef, NULL, x0 + 116, h - 132, 80, 40, SWP_NOZORDER);
        SetWindowPos(hEj, NULL, x0 + 202, h - 132, 80, 40, SWP_NOZORDER);
        SetWindowPos(hOp, NULL, x0 + 288, h - 132, 80, 40, SWP_NOZORDER);
        InvalidateRect(hwnd, NULL, TRUE);
        break;
    }
    case WM_GETMINMAXINFO: {
        MINMAXINFO* mmi = (MINMAXINFO*)lParam;
        mmi->ptMinTrackSize.x = MIN_W;
        mmi->ptMinTrackSize.y = MIN_H;
        break;
    }
    case WM_MOUSEMOVE: {
        if (!g_tracking) {
            TRACKMOUSEEVENT tme = { sizeof(tme), TME_LEAVE, hwnd, 0 };
            TrackMouseEvent(&tme);
            g_tracking = TRUE;
        }
        POINT sp = { (int)(short)LOWORD(lParam), (int)(short)HIWORD(lParam) };
        ClientToScreen(hwnd, &sp);
        HWND hInj = GetDlgItem(hwnd, IDC_INJECT);
        HWND hRef = GetDlgItem(hwnd, IDC_REFRESH);
        HWND hEj = GetDlgItem(hwnd, IDC_EJECT);
        HWND hOp = GetDlgItem(hwnd, IDC_OPTIMIZE);
        HWND list = GetDlgItem(hwnd, IDC_LIST);
        RECT ri, rr, re, ro, rl;
        GetWindowRect(hInj, &ri);
        GetWindowRect(hRef, &rr);
        GetWindowRect(hEj, &re);
        GetWindowRect(hOp, &ro);
        GetWindowRect(list, &rl);
        BOOL hi = PtInRect(&ri, sp);
        BOOL hr = PtInRect(&rr, sp);
        BOOL he = PtInRect(&re, sp);
        BOOL ho = PtInRect(&ro, sp);
        if (hi != g_hoverInject) { g_hoverInject = hi; InvalidateRect(hInj, NULL, FALSE); }
        if (hr != g_hoverRefresh) { g_hoverRefresh = hr; InvalidateRect(hRef, NULL, FALSE); }
        if (he != g_hoverEject) { g_hoverEject = he; InvalidateRect(hEj, NULL, FALSE); }
        if (ho != g_hoverOptimize) { g_hoverOptimize = ho; InvalidateRect(hOp, NULL, FALSE); }
        // 列表 hover 行
        int row = -1;
        if (PtInRect(&rl, sp)) {
            POINT lp = sp;
            ScreenToClient(list, &lp);
            RECT lc;
            GetClientRect(list, &lc);
            if (lp.y >= lc.top && lp.y < lc.bottom) {
                int idx = (lp.y - lc.top) / LIST_ITEM_H;
                if (idx >= 0 && idx < g_itemCount) row = idx;
            }
        }
        if (row != g_hoverRow) {
            int old = g_hoverRow;
            g_hoverRow = row;
            if (old >= 0) InvalidateRect(list, NULL, FALSE);
            if (row >= 0) InvalidateRect(list, NULL, FALSE);
        }
        break;
    }
    case WM_MOUSELEAVE: {
        g_tracking = FALSE;
        if (g_hoverInject) { g_hoverInject = FALSE; InvalidateRect(GetDlgItem(hwnd, IDC_INJECT), NULL, FALSE); }
        if (g_hoverRefresh) { g_hoverRefresh = FALSE; InvalidateRect(GetDlgItem(hwnd, IDC_REFRESH), NULL, FALSE); }
        if (g_hoverEject) { g_hoverEject = FALSE; InvalidateRect(GetDlgItem(hwnd, IDC_EJECT), NULL, FALSE); }
        if (g_hoverOptimize) { g_hoverOptimize = FALSE; InvalidateRect(GetDlgItem(hwnd, IDC_OPTIMIZE), NULL, FALSE); }
        if (g_hoverRow >= 0) { g_hoverRow = -1; InvalidateRect(GetDlgItem(hwnd, IDC_LIST), NULL, FALSE); }
        break;
    }
    case WM_COMMAND: {
        HWND list = GetDlgItem(hwnd, IDC_LIST);
        if (LOWORD(wParam) == IDC_REFRESH) {
            RefreshProcessList(list);
            SetStatusText(GetDlgItem(hwnd, IDC_STATUS), L"列表已刷新。");
        } else if (LOWORD(wParam) == IDC_INJECT) {
            LRESULT sel = SendMessageW(list, LB_GETCURSEL, 0, 0);
            if (sel == LB_ERR) {
                MessageBoxW(NULL, L"请先在列表中选择一个进程。", L"提示", MB_OK | MB_ICONINFORMATION);
                break;
            }
            DWORD pid = (DWORD)SendMessageW(list, LB_GETITEMDATA, (WPARAM)sel, 0);
            if (!pid) {
                MessageBoxW(NULL, L"请选择有效的进程。", L"提示", MB_OK | MB_ICONINFORMATION);
                break;
            }
            RunInjection(pid, GetDlgItem(hwnd, IDC_STATUS));
        } else if (LOWORD(wParam) == IDC_EJECT) {
            // v1.0.6.3: 卸载注入,打开命名事件并 SetEvent
            LRESULT sel = SendMessageW(list, LB_GETCURSEL, 0, 0);
            if (sel == LB_ERR) {
                MessageBoxW(NULL, L"请先在列表中选择已注入的进程。", L"提示", MB_OK | MB_ICONINFORMATION);
                break;
            }
            DWORD pid = (DWORD)SendMessageW(list, LB_GETITEMDATA, (WPARAM)sel, 0);
            if (!pid) {
                MessageBoxW(NULL, L"请选择有效的进程。", L"提示", MB_OK | MB_ICONINFORMATION);
                break;
            }
            // 打开命名事件
            wchar_t eventName[96];
            swprintf(eventName, 96, L"TwinProxy_Uninstall_%lu", pid);
            HANDLE hEvent = OpenEventW(EVENT_MODIFY_STATE, FALSE, eventName);
            if (hEvent) {
                SetEvent(hEvent);
                CloseHandle(hEvent);
                SetStatusText(GetDlgItem(hwnd, IDC_STATUS), L"已发送卸载信号，DLL 正在退出...");
                // v1.2.7.4: 起线程等 DLL 真正退出，回执到状态栏
                HANDLE eth = CreateThread(NULL, 0, EjectWaitProc, (LPVOID)(ULONG_PTR)pid, 0, NULL);
                if (eth) CloseHandle(eth);
            } else {
                MessageBoxW(NULL, L"未找到卸载事件,该进程可能未注入 TwinProxy。", L"提示", MB_OK | MB_ICONWARNING);
            }
        } else if (LOWORD(wParam) == IDC_OPTIMIZE) {
            // v1.2.0.1: 按各进程工作集实际减少量统计（旧版用 ullAvailPhys 差值，永远是 0）
            HCURSOR oldCur = SetCursor(LoadCursorW(NULL, MAKEINTRESOURCEW(32512)));  // IDC_WAIT（宽字符版）

            double freedMB = OptimizeAllMemory() / 1024.0 / 1024.0;

            SetCursor(oldCur);

            wchar_t msg[160];
            if (freedMB < 1.0)
                swprintf(msg, 160, L"内存整理完成：可回收工作集已压到最低");
            else
                swprintf(msg, 160, L"内存释放完成！回收工作集 %.0f MB", freedMB);
            SetStatusText(GetDlgItem(hwnd, IDC_STATUS), msg);
        } else if (LOWORD(wParam) == IDC_LIST && HIWORD(wParam) == LBN_SELCHANGE) {
            // 选中态由 LB_GETCURSEL/LB_GETITEMDATA 实时读取，无需缓存
        }
        break;
    }
    case WM_CLOSE:
        DestroyWindow(hwnd);
        return 0;
    case WM_DESTROY:
        KillTimer(hwnd, ANIM_TIMER_ID);
        KillTimer(hwnd, LIST_TIMER_ID);
        if (g_brushPanel) { DeleteObject(g_brushPanel); g_brushPanel = NULL; }
        if (g_brushStatus) { DeleteObject(g_brushStatus); g_brushStatus = NULL; }
        if (g_brushTitle) { DeleteObject(g_brushTitle); g_brushTitle = NULL; }  // v1.0.7.2: 补漏画刷
        if (g_font && g_font != GetStockObject(DEFAULT_GUI_FONT)) { DeleteObject(g_font); }
        if (g_titleFont) { DeleteObject(g_titleFont); g_titleFont = NULL; }
        if (g_smallFont) { DeleteObject(g_smallFont); g_smallFont = NULL; }
        StopWebPanelExe();   // v1.0.8.9: 窗口关闭 → 停 Web 面板线程
        PostQuitMessage(0);
        return 0;
    }
    return DefWindowProcW(hwnd, uMsg, wParam, lParam);
}

int WINAPI wWinMain(HINSTANCE hInstance, HINSTANCE, PWSTR, int nCmdShow) {
    // v1.2.2.8: 进入任何业务逻辑之前先自检；命中调试器则静默退出（不写日志、不弹窗）
    antidebug::enforce();
    // v1.0.8.6: 启动即写 paths.ini,让反射注入的 DLL 知道项目根目录（日志/面板定位）
    WritePathsIni();
    CleanupOnStartup();   // v1.0.8.6: 每次启动自动清理缓存/旧日志/旧版本残留
    EnsureDefaultConfig(); // v1.1.0.5: 无配置文件时自动生成默认 TwinProxy.json
    StartWebPanelExe();   // v1.0.8.9: 打开主程序即自动启动 Web 控制器并打开浏览器

    const wchar_t* clsName = L"TwinProxyInjector1218";
    WNDCLASSW wc;
    ZeroMemory(&wc, sizeof(wc));
    wc.lpfnWndProc = WndProc;
    wc.hInstance = hInstance;
    wc.hCursor = LoadCursor(NULL, IDC_ARROW);
    wc.hbrBackground = NULL;  // v1.0.8.6: 背景交给 DWM 亚克力 backdrop
    wc.lpszClassName = clsName;
    if (!RegisterClassW(&wc)) {
        MessageBoxW(NULL, L"窗口类注册失败", L"TwinProxy 注入器", MB_ICONERROR);
        return 1;
    }

    HWND hwnd = CreateWindowW(clsName, L"TwinProxy我的世界端口包转发注入",
                              WS_OVERLAPPEDWINDOW,
                              CW_USEDEFAULT, CW_USEDEFAULT, MIN_W, MIN_H,
                              NULL, NULL, hInstance, NULL);
    if (!hwnd) {
        MessageBoxW(NULL, L"窗口创建失败", L"TwinProxy 注入器", MB_ICONERROR);
        return 1;
    }
    ShowWindow(hwnd, nCmdShow);
    UpdateWindow(hwnd);

    // Auto path: if client A is already visible, ask once and inject right away.
    DWORD aPid = find_a_process();
    if (aPid) {
        wchar_t prompt[256];
        int cand = a_process_candidate_count();
        if (cand > 1) {
            swprintf(prompt, 256,
                     L"检测到 %d 个候选 A 进程（可能含卡死残留），已选最新的 PID %lu。\n\n仍要注入吗？",
                     cand, aPid);
        } else {
            swprintf(prompt, 256, L"检测到客户端 A（网易 1.21.8），PID %lu。\n\n是否立即注入代理？", aPid);
        }
        if (MessageBoxW(NULL, prompt, L"TwinProxy 注入器", MB_YESNO | MB_ICONQUESTION) == IDYES) {
            RunInjection(aPid, GetDlgItem(hwnd, IDC_STATUS));
        }
    } else {
        SetStatusText(GetDlgItem(hwnd, IDC_STATUS),
                      L"未检测到 A 窗口，请在列表中选择一个 Java 进程后点“注入选中进程”。");
    }

    MSG msg;
    while (GetMessageW(&msg, NULL, 0, 0) > 0) {
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }
    return (int)msg.wParam;
}
