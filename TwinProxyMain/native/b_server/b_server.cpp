// b_server.cpp — TwinProxy 假服务器（v1.2.7.8 由 6 个编译单元合并回单文件）
// 顺序：lifecycle → transport → login → forwarding → registry_data → bindings
// 合并说明：原各文件均处于 namespace proxy_server，跨文件的前置声明已随内容保留，
// v1.2.7.9：internal.h 也已并入 b_server.h，整个 b_server 模块只剩 .cpp + .h 两个文件。
#include "b_server.h"
#include "../jni/jni_strings.h"
#include "jvm/jvm_api.h"
#include "logging/log_texts.h"
#include "world/world_api.h"
#include "netty/netty_api.h"
#include <atomic>
#include "bootstrap/bootstrap_api.h"
#include <thread>
#include <unordered_map>
#include <stdexcept>
#include "rule_engine/policy_rules.h"
#include <mutex>
#include <vector>
#include <deque>

// =========================================================================
//  原 b_server\lifecycle.cpp
// =========================================================================
// lifecycle.cpp — ServerState 实例 / ControlClaim 仲裁 / A 输入锁 / pending 清理




namespace proxy_server {

// 全局唯一实例（原 state.cpp 迁入；ServerState 定义在 internal.h/state.h）
ServerState server;

// A input lock: after injection, A must not control the player - B does.
static HWND g_aWindow = nullptr;

// v1.0.8.6: Vape ControlClaim 借鉴,控制权仲裁状态机。
// 谁在控制玩家：B_CONTROL=转发中且 A 输入锁生效；A_CONTROL=输入锁释放（A 自理）；
// SUSPENDED=代理挂起（DEL/Compass 暂停，A 自理输入）。状态变化写日志，供 web 面板显示。
static std::atomic<int> g_claim{0};  // 0=None 1=AControl 2=BControl 3=Suspended

static const char* ClaimName(int c) {
    switch (c) {
        case 1: return "A_CONTROL";
        case 2: return "B_CONTROL";
        case 3: return "SUSPENDED";
        default: return "NONE";
    }
}

void SetControlClaim(int claim) {
    int old = g_claim.exchange(claim, std::memory_order_acq_rel);
    if (old != claim) {
        LogText(logtext::LT_CLAIM_01, ClaimName(old), ClaimName(claim));
    }
}

int ControlClaimState() {
    return g_claim.load(std::memory_order_acquire);
}

// A's window titles: in-game "Minecraft 1.21.8 · <server> ..." or the neoforge
// loading screen "Minecraft NeoForge Loading ...". B's window ("Minecraft*
// Forge 1.21.11 ...") contains neither token, so it is excluded.
static BOOL IsAWindowTitle(const wchar_t* title) {
    if (!wcsstr(title, L"Minecraft"))
        return FALSE;
    return wcsstr(title, L"1.21.8") != NULL || wcsstr(title, L"NeoForge") != NULL;
}

static BOOL CALLBACK FindAWindowDeactivate(HWND hwnd, LPARAM) {
    wchar_t title[512];
    if (GetWindowTextW(hwnd, title, (int)(sizeof(title) / sizeof(title[0]))) <= 0)
        return TRUE;
    if (!IsAWindowTitle(title))
        return TRUE;
    DWORD pid = 0;
    GetWindowThreadProcessId(hwnd, &pid);
    if (pid != GetCurrentProcessId())
        return TRUE;
    g_aWindow = hwnd;
    LONG ex = GetWindowLongW(hwnd, GWL_EXSTYLE);
    SetWindowLongW(hwnd, GWL_EXSTYLE, ex | WS_EX_NOACTIVATE);
    // Force focus away immediately: WS_EX_NOACTIVATE only prevents future
    // activation; the window may still be active right now, and MC would keep
    // consuming input until it loses focus.
    PostMessageW(hwnd, WM_KILLFOCUS, 0, 0);
    LogText(logtext::LT_INPUTLOCK_01);
    return FALSE;
}

static BOOL CALLBACK FindAWindowRestore(HWND hwnd, LPARAM) {
    wchar_t title[512];
    if (GetWindowTextW(hwnd, title, (int)(sizeof(title) / sizeof(title[0]))) <= 0)
        return TRUE;
    if (!IsAWindowTitle(title))
        return TRUE;
    DWORD pid = 0;
    GetWindowThreadProcessId(hwnd, &pid);
    if (pid != GetCurrentProcessId())
        return TRUE;
    LONG ex = GetWindowLongW(hwnd, GWL_EXSTYLE);
    SetWindowLongW(hwnd, GWL_EXSTYLE, ex & ~WS_EX_NOACTIVATE);
    LogText(logtext::LT_INPUTLOCK_02);
    return FALSE;
}

void ApplyAInputLock() {
    // v1.0.8.6: 节流,转发路径每包都会调用本函数（BServer_ForwardToB 顶部），
    static std::atomic<unsigned long long> s_lastEvalMs{0};
    unsigned long long nowMs = GetTickCount64();
    unsigned long long lastEval = s_lastEvalMs.load(std::memory_order_relaxed);
    if (lastEval != 0 && nowMs - lastEval < 250) {
        return;
    }
    s_lastEvalMs.store(nowMs, std::memory_order_relaxed);

    if (g_aWindow && IsWindow(g_aWindow)) {
        LONG ex = GetWindowLongW(g_aWindow, GWL_EXSTYLE);
        if (!(ex & WS_EX_NOACTIVATE)) {
            SetWindowLongW(g_aWindow, GWL_EXSTYLE, ex | WS_EX_NOACTIVATE);
            PostMessageW(g_aWindow, WM_KILLFOCUS, 0, 0);
            SetControlClaim(2);  // B_CONTROL
            return;
        }
        // v1.0.7.7: 网易 MC 会主动重新激活窗口（SetActiveWindow/SetForegroundWindow），
        if (GetForegroundWindow() == g_aWindow) {
            PostMessageW(g_aWindow, WM_KILLFOCUS, 0, 0);
        }
        SetControlClaim(2);  // B_CONTROL（幂等，状态未变则不写日志）
        return;
    }
    g_aWindow = nullptr;
    EnumWindows(FindAWindowDeactivate, 0);
    SetControlClaim(2);  // B_CONTROL
}

void ReleaseAInputLock() {
    if (g_aWindow && IsWindow(g_aWindow)) {
        LONG ex = GetWindowLongW(g_aWindow, GWL_EXSTYLE);
        SetWindowLongW(g_aWindow, GWL_EXSTYLE, ex & ~WS_EX_NOACTIVATE);
        g_aWindow = nullptr;
        SetControlClaim(1);  // A_CONTROL
        return;
    }
    g_aWindow = nullptr;
    EnumWindows(FindAWindowRestore, 0);
    SetControlClaim(1);  // A_CONTROL
}

// v1.0.8.6: 代理挂起（Compass 暂停/DEL）,仲裁态 SUSPENDED，A 拿回输入。
// 与 ReleaseAInputLock 的区别：显式标记暂停而非仅"未激活"，web 面板可区分。
void SuspendControlClaim() {
    ReleaseAInputLock();       // 内部置 A_CONTROL，随后覆盖为 SUSPENDED
    SetControlClaim(3);
}

void clearPendingPackets(JNIEnv* env) {
    for (jobject packet : server.pendingPackets)
        env->DeleteGlobalRef(packet);
    server.pendingPackets.clear();
}

void closeARemoteConnection(JNIEnv* env) {
    if (!server.refs.connectionChannelFid || !server.refs.channel.closeMid)
        return;
    jobject conn;
    {
        std::lock_guard<std::mutex> l(server.targetMutex);
        conn = server.targetConnection ? env->NewLocalRef(server.targetConnection) : nullptr;
    }
    if (!conn) {
        LogText(logtext::LT_DUMP_13);
        return;
    }
    jobject aChannel = env->GetObjectField(conn, server.refs.connectionChannelFid);
    env->DeleteLocalRef(conn);
    if (!aChannel) {
        if (env->ExceptionCheck())
            env->ExceptionClear();
        LogText(logtext::LT_DUMP_14);
        return;
    }
    jobject future = env->CallObjectMethod(aChannel, server.refs.channel.closeMid);
    if (env->ExceptionCheck())
        LogAndClearException(env, JniS(kJ_0407));
    else
        LogText(logtext::LT_DUMP_15);
    if (future)
        env->DeleteLocalRef(future);
    env->DeleteLocalRef(aChannel);

    std::lock_guard<std::mutex> l(server.targetMutex);
    if (server.targetConnection) {
        env->DeleteGlobalRef(server.targetConnection);
        server.targetConnection = nullptr;
    }
}

bool waitNettyFuture(JNIEnv* env, jobject future) {
    if (!future || env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    jclass cls = env->GetObjectClass(future);
    jmethodID await = env->GetMethodID(cls, JniS(kJ_0135), JniS(kJ_0136));
    jmethodID success = env->GetMethodID(cls, JniS(kJ_0137), JniS(kJ_0089));
    bool ok = false;
    if (await && success && !env->ExceptionCheck()) {
        jboolean done = env->CallBooleanMethod(future, await, (jlong)5000);
        if (!env->ExceptionCheck() && done)
            ok = env->CallBooleanMethod(future, success);
    }
    if (env->ExceptionCheck())
        env->ExceptionClear();
    env->DeleteLocalRef(cls);
    env->DeleteLocalRef(future);
    return ok;
}

} // namespace proxy_server

using namespace proxy_server;

bool InstallBServer(JNIEnv* env) {
    if (server.bound)
        return true;
    LogText(logtext::LT_DLL_01, __DATE__, __TIME__);
    jobject mcLoader = GetMinecraftClassLoader(env, g_jvmti);
    if (!mcLoader)
        return false;
    if (!server.bindingsReady) {
        LogText(logtext::LT_BSERVER_10);
        server.bindingsReady =
            defineInitClass(env, mcLoader) && defineHandlerClass(env, mcLoader) &&
            cacheJavaRefs(env, mcLoader);
        LogText(logtext::LT_BSERVER_11, server.bindingsReady ? 1 : 0);
    }
    {
        std::lock_guard<std::mutex> lock(server.gateMutex);
        server.gateCancelled = false;
        server.clientConnected = false;
    }
    server.midSession.store(false);
    server.stopping.store(false);
    LogText(logtext::LT_BSERVER_12);
    bool ok = server.bindingsReady && bindServer(env, mcLoader);
    LogText(logtext::LT_BSERVER_13, ok ? 1 : 0);
    // v1.1.0.1: 内嵌 Web 监控面板由 EXE 端独占（web_panel_exe.cpp，127.0.0.1:60215）；
    //           DLL 端面板 web_panel.cpp 已移除，避免重复监听同一端口。
    if (ok) {
        server.bound = true;
        LogText(logtext::LT_BSERVER_14);
        startLanAnnouncement(env, mcLoader);
        LogText(logtext::LT_BSERVER_15);
        ApplyAInputLock();
        LogText(logtext::LT_BSERVER_16);
    }
    env->DeleteGlobalRef(mcLoader);
    return ok;
}

bool BServer_IsBActive() {
    return !server.stopping.load() && server.clientState.load(std::memory_order_acquire) == ClientState::Play;
}

std::recursive_mutex& BServer_DispatchMutex() {
    return server.dispatchMutex;
}

void BServer_CheckLoginTimeout(JNIEnv* env) {
    std::lock_guard<std::recursive_mutex> lock(server.dispatchMutex);
    if (!server.handoff.expired() && server.handoff.state() != LoginHandoff::State::Failed)
        return;
    server.handoff.fail();
    clearPendingPackets(env);
    jobject ch;
    {
        std::lock_guard<std::mutex> guard(server.clientMutex);
        ch = server.clientChannel ? env->NewLocalRef(server.clientChannel) : nullptr;
    }
    if (ch) {
        jobject future = env->CallObjectMethod(ch, server.refs.channel.closeMid);
        if (future)
            env->DeleteLocalRef(future);
        env->DeleteLocalRef(ch);
    }
    LogAndClearException(env, JniS(kJ_0408));
    server.handoff.reset();
    LogText(logtext::LT_MID_LOGIN_03);
}

void BServer_RequestStop() {
    server.stopping.store(true);
    {
        std::lock_guard<std::mutex> lock(server.gateMutex);
        server.clientConnected = false;
        server.gateCancelled = true;
    }
    server.gateChanged.notify_all();
}

bool StopBServer(JNIEnv* env) {
    BServer_RequestStop();
    ReleaseAInputLock();
    bool ok = true;
    auto close = [&](jobject channel) -> bool {
        if (!channel)
            return true;
        jobject future = env->CallObjectMethod(channel, server.refs.channel.closeMid);
        bool closed = waitNettyFuture(env, future);
        if (!closed)
            ok = false;
        return closed;
    };
    close(server.listener);
    {
        std::lock_guard<std::mutex> lock(server.childrenMutex);
        std::vector<jweak> pending;
        for (jweak weak : server.children) {
            jobject channel = env->NewLocalRef(weak);
            bool closed = !env->ExceptionCheck();
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                ok = false;
            }
            if (channel) {
                closed = close(channel);
                env->DeleteLocalRef(channel);
            }
            if (closed)
                env->DeleteWeakGlobalRef(weak);
            else
                pending.push_back(weak);
        }
        server.children.swap(pending);
    }
    if (server.lanPinger) {
        jclass cls = env->GetObjectClass(server.lanPinger);
        jmethodID interrupt = env->GetMethodID(cls, JniS(kJ_0138), JniS(kJ_0011));
        jmethodID join = env->GetMethodID(cls, JniS(kJ_0139), JniS(kJ_0140));
        jmethodID alive = env->GetMethodID(cls, JniS(kJ_0141), JniS(kJ_0089));
        if (interrupt && join && alive && !env->ExceptionCheck()) {
            env->CallVoidMethod(server.lanPinger, interrupt);
            if (!env->ExceptionCheck())
                env->CallVoidMethod(server.lanPinger, join, (jlong)5000);
            if (!env->ExceptionCheck() && env->CallBooleanMethod(server.lanPinger, alive))
                ok = false;
        } else
            ok = false;
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            ok = false;
        }
        env->DeleteLocalRef(cls);
    }
    if (server.eventLoop) {
        jclass cls = env->GetObjectClass(server.eventLoop);
        jmethodID shutdown = env->GetMethodID(cls, JniS(kJ_0108), JniS(kJ_0109));
        if (shutdown && !env->ExceptionCheck()) {
            jobject future = env->CallObjectMethod(server.eventLoop, shutdown);
            if (!waitNettyFuture(env, future))
                ok = false;
        } else {
            env->ExceptionClear();
            ok = false;
        }
        env->DeleteLocalRef(cls);
    }
    {
        std::unique_lock<std::mutex> lock(server.gateMutex);
        if (!server.gateChanged.wait_for(lock, std::chrono::seconds(5), [] { return server.gateTasks == 0; }))
            ok = false;
    }
    if (!ok) {
        // v1.2.8.9: 这里原来直接 return false，跳过下面所有 DeleteGlobalRef，
        // 而且 server.bound 仍是 true。后果是下次 InstallBServer 见 bound 直接
        // 返回 true 跳过绑定，B 端彻底起不来，同时十来个 jclass/jobject 全局引用永久泄漏。
        // 改成失败也照样释放：引用放干净，bound 交给末尾统一清，允许重试。
        LogText(logtext::LT_STOP_06);
    }
    auto release = [&](jobject& ref) {
        if (ref) {
            env->DeleteGlobalRef(ref);
            ref = nullptr;
        }
    };
    release(server.listener);
    release(server.eventLoop);
    release(server.lanPinger);
    {
        std::lock_guard<std::mutex> lock(server.clientMutex);
        release(server.clientChannel);
        server.clientState.store(ClientState::AwaitHandshake);
    }
    {
        std::lock_guard<std::mutex> lock(server.targetMutex);
        release(server.targetConnection);
    }
    release(server.aPlayer.uuid);
    release(server.bPlayer.uuid);
    if (server.aPlayer.name) {
        env->DeleteGlobalRef(server.aPlayer.name);
        server.aPlayer.name = nullptr;
    }
    if (server.bPlayer.name) {
        env->DeleteGlobalRef(server.bPlayer.name);
        server.bPlayer.name = nullptr;
    }
    if (server.bPlayer.profile) {
        env->DeleteGlobalRef(server.bPlayer.profile);
        server.bPlayer.profile = nullptr;
    }
    if (server.aPlayer.profile) {
        env->DeleteGlobalRef(server.aPlayer.profile);
        server.aPlayer.profile = nullptr;
    }
    server.aPlayer.ready = false;
    server.bPlayer.ready = false;
    server.bound = false;
    server.midSession.store(false);
    server.bPlayPending = false;
    server.bPlayReady = false;
    server.bFinishSent = false;
    {
        std::lock_guard<std::recursive_mutex> lock(server.dispatchMutex);
        clearPendingPackets(env);
        if (server.cachedTagsPacket) {
            env->DeleteGlobalRef(server.cachedTagsPacket);
            server.cachedTagsPacket = nullptr;
        }
        server.handoff.reset();
        // Per-session protocol refs extracted from A's live connection.
        if (server.refs.playServerboundProto) {
            env->DeleteGlobalRef(server.refs.playServerboundProto);
            server.refs.playServerboundProto = nullptr;
        }
        if (server.refs.playClientboundProto) {
            env->DeleteGlobalRef(server.refs.playClientboundProto);
            server.refs.playClientboundProto = nullptr;
        }
    }
    LogText(logtext::LT_STOP_07);
    return ok;
}

bool BServer_IsLoginIntention(JNIEnv* env, jobject packet) {
    if (!env || !packet)
        return false;
    if (!server.refs.intentPacketCls || !env->IsInstanceOf(packet, server.refs.intentPacketCls))
        return false;
    if (!server.refs.intentionPacketIntentFid || !server.refs.clientIntentLogin)
        return false;
    jobject intent = env->GetObjectField(packet, server.refs.intentionPacketIntentFid);
    if (!intent)
        return false;
    bool isLogin = env->IsSameObject(intent, server.refs.clientIntentLogin);
    env->DeleteLocalRef(intent);
    return isLogin;
}

bool BServer_WaitForBConnected(int timeoutMs) {
    std::unique_lock<std::mutex> lock(server.gateMutex);
    if (server.clientConnected)
        return true;
    if (timeoutMs < 0) {
        server.gateChanged.wait(lock, [] { return server.clientConnected || server.gateCancelled; });
        return server.clientConnected;
    }
    server.gateChanged.wait_for(lock, std::chrono::milliseconds(timeoutMs),
                                [] { return server.clientConnected || server.gateCancelled; });
    return server.clientConnected;
}

bool BServer_BlockAMainThreadUntilBConnected(JNIEnv* env) {
    if (!env || !g_jvmti)
        return false;
    if (BServer_WaitForBConnected(0))
        return true;

    jobject mcLoader = GetMinecraftClassLoader(env, g_jvmti);
    if (!mcLoader) {
        LogText(logtext::LT_DUMP_16);
        return false;
    }
    if (!defineMainGateClass(env, mcLoader)) {
        env->DeleteGlobalRef(mcLoader);
        return false;
    }

    jclass minecraftCls = LoadClassInLoader(env, mcLoader, "net.minecraft.client.Minecraft");
    env->DeleteGlobalRef(mcLoader);
    if (!minecraftCls) {
        LogText(logtext::LT_DUMP_17);
        return false;
    }

    jmethodID getInstanceMid = findMethodByDescriptor(minecraftCls, JniS(kJ_0168), true);
    jmethodID executeMid = env->GetMethodID(minecraftCls, JniS(kJ_0142), JniS(kJ_0143));
    if (env->ExceptionCheck())
        env->ExceptionClear();
    if (!getInstanceMid || !executeMid) {
        LogText(logtext::LT_DUMP_18);
        env->DeleteLocalRef(minecraftCls);
        return false;
    }

    jobject minecraft = env->CallStaticObjectMethod(minecraftCls, getInstanceMid);
    jobject gate = env->NewObject(server.refs.mainGateClass, server.refs.mainGateCtor);
    if (!minecraft || !gate || env->ExceptionCheck()) {
        if (env->ExceptionCheck())
            env->ExceptionClear();
        LogText(logtext::LT_DUMP_19);
        if (gate)
            env->DeleteLocalRef(gate);
        if (minecraft)
            env->DeleteLocalRef(minecraft);
        env->DeleteLocalRef(minecraftCls);
        return false;
    }

    {
        std::lock_guard<std::mutex> lock(server.gateMutex);
        if (server.gateCancelled) {
            env->DeleteLocalRef(gate);
            env->DeleteLocalRef(minecraft);
            env->DeleteLocalRef(minecraftCls);
            return false;
        }
        ++server.gateTasks;
    }
    env->CallVoidMethod(minecraft, executeMid, gate);
    bool ok = !env->ExceptionCheck();
    if (!ok) {
        env->ExceptionClear();
        std::lock_guard<std::mutex> lock(server.gateMutex);
        --server.gateTasks;
        server.gateChanged.notify_all();
    }
    LogText(logtext::LT_DUMP_20, ok ? "queued" : "queue failed");

    env->DeleteLocalRef(gate);
    env->DeleteLocalRef(minecraft);
    env->DeleteLocalRef(minecraftCls);
    return ok;
}

void BServer_SetTargetConnection(JNIEnv* env, jobject connection) {
    std::lock_guard<std::mutex> l(server.targetMutex);
    if (server.targetConnection)
        env->DeleteGlobalRef(server.targetConnection);
    server.targetConnection = connection ? env->NewGlobalRef(connection) : nullptr;
    LogText(logtext::LT_BSERVER_17, (void*)server.targetConnection);
}

LiveConnectionState BServer_TryCaptureLiveConnection(JNIEnv* env) {
    if (!env)
        return LiveConnectionState::Failed;
    jobject loader = GetMinecraftClassLoader(env, g_jvmti);
    if (!loader)
        return LiveConnectionState::Failed;
    // Session-specific lookups must be retried even when the server refs are cached.
    bool ready = refreshMidSessionRefs(env, loader);
    env->DeleteGlobalRef(loader);
    if (!ready)
        return LiveConnectionState::Failed;
    if (env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0409));
        return LiveConnectionState::Failed;
    }
    jobject mc = env->CallStaticObjectMethod(server.refs.minecraftCls, server.refs.mcGetInstanceMid);
    if (!mc || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0410));
        return LiveConnectionState::Failed;
    }
    jobject cpl = env->CallObjectMethod(mc, server.refs.mcGetConnectionMid);
    env->DeleteLocalRef(mc);
    if (env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0411));
        return LiveConnectionState::Failed;
    }
    if (!cpl)
        return LiveConnectionState::NotConnected;
    jobject conn = env->CallObjectMethod(cpl, server.refs.cplGetConnectionMid);
    env->DeleteLocalRef(cpl);
    if (!conn || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0412));
        return LiveConnectionState::Failed;
    }

    jobject channel = env->GetObjectField(conn, server.refs.connectionChannelFid);
    if (!channel || env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(conn);
        LogText(logtext::LT_MID_SESSION_01);
        return LiveConnectionState::Failed;
    }
    jobject pipeline = env->CallObjectMethod(channel, server.refs.channel.pipelineMid);
    env->DeleteLocalRef(channel);
    if (!pipeline || env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(conn);
        LogText(logtext::LT_MID_SESSION_02);
        return LiveConnectionState::Failed;
    }
    bool attached = RelayHandler_AttachToPipelineObject(env, pipeline);
    env->DeleteLocalRef(pipeline);
    if (!attached) {
        env->DeleteLocalRef(conn);
        return LiveConnectionState::Failed;
    }
    BServer_SetTargetConnection(env, conn);
    env->DeleteLocalRef(conn);

    server.midSession.store(true, std::memory_order_release);
    LogText(logtext::LT_MID_SESSION_03);
    return LiveConnectionState::Captured;
}


// =========================================================================
//  原 b_server\transport.cpp
// =========================================================================
// transport.cpp — B 通道初始化 / 协议切换 / 类定义 / LAN 公告 / 端口绑定



namespace proxy_server {

void ReleaseAInputLock();  // lifecycle.cpp

bool ensureBPlayProtocols(JNIEnv* env) {
    if (server.refs.playServerboundProto && server.refs.playClientboundProto)
        return true;
    // v1.0.6.0: DLL 只做透明转发，不做包ID重写。
    // 包ID重写和过滤由 Mod（TwinProxyPatch）在 B 端完成。
    // 这里只是从 A 的 live connection 提取原版编解码器，让 DLL 能正确转发包。
    LogText(logtext::LT_BSERVER_18);
    jobject conn;
    {
        std::lock_guard<std::mutex> l(server.targetMutex);
        conn = server.targetConnection ? env->NewLocalRef(server.targetConnection) : nullptr;
    }
    if (!conn)
        return false;
    jobject channel = env->GetObjectField(conn, server.refs.connectionChannelFid);
    env->DeleteLocalRef(conn);
    if (!channel || env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    jobject pipeline = env->CallObjectMethod(channel, server.refs.channel.pipelineMid);
    env->DeleteLocalRef(channel);
    if (!pipeline || env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }

    jobject dec = env->CallObjectMethod(pipeline, server.refs.pipeline.getClassMid, server.refs.packetDecoderCls);
    if (!dec && env->ExceptionCheck())
        env->ExceptionClear();
    jobject decProto = nullptr;
    if (dec) {
        decProto = env->GetObjectField(dec, server.refs.packetDecoderProtoFid);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(dec);
    }
    jobject enc = env->CallObjectMethod(pipeline, server.refs.pipeline.getClassMid, server.refs.packetEncoderCls);
    if (!enc && env->ExceptionCheck())
        env->ExceptionClear();
    jobject encProto = nullptr;
    if (enc) {
        encProto = env->GetObjectField(enc, server.refs.packetEncoderProtoFid);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(enc);
    }
    env->DeleteLocalRef(pipeline);
    if (!decProto || !encProto)
        return false;

    // A's connection must actually be in PLAY before we adopt its codecs.
    bool decPlay = false, encPlay = false;
    jobject decId = env->CallObjectMethod(decProto, server.refs.protocolInfoIdMid);
    if (decId && !env->ExceptionCheck() && server.refs.protoPlay && env->IsSameObject(decId, server.refs.protoPlay))
        decPlay = true;
    if (decId)
        env->DeleteLocalRef(decId);
    if (env->ExceptionCheck())
        env->ExceptionClear();
    jobject encId = env->CallObjectMethod(encProto, server.refs.protocolInfoIdMid);
    if (encId && !env->ExceptionCheck() && server.refs.protoPlay && env->IsSameObject(encId, server.refs.protoPlay))
        encPlay = true;
    if (encId)
        env->DeleteLocalRef(encId);
    if (env->ExceptionCheck())
        env->ExceptionClear();
    if (!decPlay || !encPlay) {
        env->DeleteLocalRef(decProto);
        env->DeleteLocalRef(encProto);
        return false;
    }

    // 语义（调用处 switchBProtocol(decoderProto, encoderProto)）：
    server.refs.playServerboundProto = env->NewGlobalRef(decProto);
    server.refs.playClientboundProto = env->NewGlobalRef(encProto);
    env->DeleteLocalRef(decProto);
    env->DeleteLocalRef(encProto);
    LogText(logtext::LT_BSERVER_19,
          (void*)server.refs.playServerboundProto, (void*)server.refs.playClientboundProto);
    return true;
}

void switchBProtocol(JNIEnv* env, jobject channel, jobject decoderProto, jobject encoderProto) {
    if (!channel || !decoderProto || !encoderProto)
        return;
    jobject pipeline = env->CallObjectMethod(channel, server.refs.channel.pipelineMid);
    if (!pipeline || env->ExceptionCheck()) {
        env->ExceptionClear();
        return;
    }

    // Decoder: either the live PacketDecoder or the placeholder left by the
    // terminal-packet swap (UnconfiguredPipelineHandler$Inbound).
    jobject decoder = env->CallObjectMethod(pipeline, server.refs.pipeline.getClassMid, server.refs.packetDecoderCls);
    if (!decoder && env->ExceptionCheck())
        env->ExceptionClear();
    if (!decoder && server.refs.unconfiguredInboundCls) {
        decoder = env->CallObjectMethod(pipeline, server.refs.pipeline.getClassMid, server.refs.unconfiguredInboundCls);
        if (!decoder && env->ExceptionCheck())
            env->ExceptionClear();
    }
    if (decoder) {
        jobject name = env->NewStringUTF("decoder");
        jobject nd = env->NewObject(server.refs.packetDecoderCls, server.refs.packetDecoderCtor, decoderProto);
        if (nd && !env->ExceptionCheck())
            env->CallObjectMethod(pipeline, server.refs.pipeline.replaceMid, decoder, name, nd);
        else if (env->ExceptionCheck())
            env->ExceptionClear();
        if (name)
            env->DeleteLocalRef(name);
        if (nd)
            env->DeleteLocalRef(nd);
        env->DeleteLocalRef(decoder);
    }

    // Encoder: same treatment (placeholder is UnconfiguredPipelineHandler$Outbound).
    jobject encoder = env->CallObjectMethod(pipeline, server.refs.pipeline.getClassMid, server.refs.packetEncoderCls);
    if (!encoder && env->ExceptionCheck())
        env->ExceptionClear();
    if (!encoder && server.refs.unconfiguredOutboundCls) {
        encoder = env->CallObjectMethod(pipeline, server.refs.pipeline.getClassMid, server.refs.unconfiguredOutboundCls);
        if (!encoder && env->ExceptionCheck())
            env->ExceptionClear();
    }
    if (encoder) {
        jobject name = env->NewStringUTF("encoder");
        jobject ne = env->NewObject(server.refs.packetEncoderCls, server.refs.packetEncoderCtor, encoderProto);
        if (ne && !env->ExceptionCheck())
            env->CallObjectMethod(pipeline, server.refs.pipeline.replaceMid, encoder, name, ne);
        else if (env->ExceptionCheck())
            env->ExceptionClear();
        if (name)
            env->DeleteLocalRef(name);
        if (ne)
            env->DeleteLocalRef(ne);
        env->DeleteLocalRef(encoder);
    }

    // The terminal-packet swap pauses auto-read; resume it for the new codec.
    jobject cfg = env->CallObjectMethod(channel, server.refs.channel.configMid);
    if (cfg && !env->ExceptionCheck() && server.refs.channel.configSetAutoReadMid) {
        env->CallObjectMethod(cfg, server.refs.channel.configSetAutoReadMid, (jboolean)JNI_TRUE);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(cfg);
    } else if (cfg && env->ExceptionCheck())
        env->ExceptionClear();
    env->DeleteLocalRef(pipeline);
}

void JNICALL Native_ServerInit_initChannel(JNIEnv* env, jobject, jobject ch) {
    try {
        RuntimeCallback callback;
        if (!callback || server.stopping.load()) {
        if (server.refs.channel.closeMid)
            env->CallObjectMethod(ch, server.refs.channel.closeMid);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        return;
    }
    {
        std::lock_guard<std::mutex> lock(server.childrenMutex);
        for (auto it = server.children.begin(); it != server.children.end();) {
            if (env->IsSameObject(*it, nullptr)) {
                env->DeleteWeakGlobalRef(*it);
                it = server.children.erase(it);
            } else
                ++it;
        }
        jweak weak = env->NewWeakGlobalRef(ch);
        if (weak)
            server.children.push_back(weak);
    }
    LogText(logtext::LT_BSERVER_20, (void*)ch);

    if (server.refs.channel.configMid && server.refs.channel.configSetOptionMid && server.refs.channel.tcpNoDelayOption &&
        server.refs.channel.booleanTrue) {
        jobject cfg = env->CallObjectMethod(ch, server.refs.channel.configMid);
        if (cfg && !env->ExceptionCheck()) {
            env->CallBooleanMethod(cfg, server.refs.channel.configSetOptionMid, server.refs.channel.tcpNoDelayOption,
                                   server.refs.channel.booleanTrue);
            if (env->ExceptionCheck())
                env->ExceptionClear();
            else
                LogText(logtext::LT_BSERVER_21);
            env->DeleteLocalRef(cfg);
        } else if (env->ExceptionCheck())
            env->ExceptionClear();
    }

    jobject pipeline = env->CallObjectMethod(ch, server.refs.channel.pipelineMid);
    if (env->ExceptionCheck() || !pipeline) {
        env->ExceptionClear();
        LogText(logtext::LT_PIPELINE_01);
        return;
    }

    // 1.21.8 pipeline: splitter, decoder(handshake SERVERBOUND), bside, prepender, encoder.
    jobject monitor = nullptr;
    if (server.refs.bandwidthMonitorCls && server.refs.bandwidthMonitorCtor && server.refs.localSampleLoggerCls &&
        server.refs.localSampleLoggerCtor) {
        jobject logger = env->NewObject(server.refs.localSampleLoggerCls, server.refs.localSampleLoggerCtor, (jint)100);
        if (logger && !env->ExceptionCheck())
            monitor = env->NewObject(server.refs.bandwidthMonitorCls, server.refs.bandwidthMonitorCtor, logger);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        if (logger)
            env->DeleteLocalRef(logger);
    }

    jobject splitter = nullptr;
    if (server.refs.varintFrameDecoderCls && server.refs.varintFrameDecoderCtor) {
        splitter = env->NewObject(server.refs.varintFrameDecoderCls, server.refs.varintFrameDecoderCtor, monitor);
        if (env->ExceptionCheck()) {
            LogAndClearException(env, JniS(kJ_0369));
            splitter = nullptr;
        }
    }
    if (monitor)
        env->DeleteLocalRef(monitor);
    if (splitter) {
        jobject name = env->NewStringUTF("splitter");
        env->CallObjectMethod(pipeline, server.refs.pipeline.addLastMid, name, splitter);
        if (env->ExceptionCheck())
            LogAndClearException(env, JniS(kJ_0370));
        env->DeleteLocalRef(name);
        env->DeleteLocalRef(splitter);
    } else {
        LogText(logtext::LT_SPLITTER_01);
        env->CallObjectMethod(ch, server.refs.channel.closeMid);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(pipeline);
        return;
    }

    jobject hsProto = server.refs.handshakeServerboundFid
                          ? env->GetStaticObjectField(server.refs.handshakeProtocolsCls,
                                                      server.refs.handshakeServerboundFid)
                          : nullptr;
    jobject decoder = nullptr;
    if (hsProto && server.refs.packetDecoderCls && server.refs.packetDecoderCtor) {
        decoder = env->NewObject(server.refs.packetDecoderCls, server.refs.packetDecoderCtor, hsProto);
        if (env->ExceptionCheck()) {
            LogAndClearException(env, JniS(kJ_0371));
            decoder = nullptr;
        }
    }
    if (hsProto)
        env->DeleteLocalRef(hsProto);
    if (decoder) {
        jobject name = env->NewStringUTF("decoder");
        env->CallObjectMethod(pipeline, server.refs.pipeline.addLastMid, name, decoder);
        if (env->ExceptionCheck())
            LogAndClearException(env, JniS(kJ_0372));
        env->DeleteLocalRef(name);
        env->DeleteLocalRef(decoder);
    }

    jobject handler = env->NewObject(server.refs.handlerClass, server.refs.handlerCtor);
    if (handler) {
        jstring name = env->NewStringUTF("bside");
        env->CallObjectMethod(pipeline, server.refs.pipeline.addLastMid, name, handler);
        if (env->ExceptionCheck())
            LogAndClearException(env, JniS(kJ_0373));
        env->DeleteLocalRef(name);
        env->DeleteLocalRef(handler);
    }

    jobject prepender = nullptr;
    if (server.refs.varintPrependerCls && server.refs.varintPrependerCtor) {
        prepender = env->NewObject(server.refs.varintPrependerCls, server.refs.varintPrependerCtor);
        if (env->ExceptionCheck()) {
            LogAndClearException(env, JniS(kJ_0374));
            prepender = nullptr;
        }
    }
    if (prepender) {
        jobject name = env->NewStringUTF("prepender");
        env->CallObjectMethod(pipeline, server.refs.pipeline.addLastMid, name, prepender);
        if (env->ExceptionCheck())
            LogAndClearException(env, JniS(kJ_0375));
        env->DeleteLocalRef(name);
        env->DeleteLocalRef(prepender);
    }

    jobject loginCb = server.refs.loginClientboundFid
                          ? env->GetStaticObjectField(server.refs.loginProtocolsCls,
                                                      server.refs.loginClientboundFid)
                          : nullptr;
    jobject encoder = nullptr;
    if (loginCb && server.refs.packetEncoderCls && server.refs.packetEncoderCtor) {
        encoder = env->NewObject(server.refs.packetEncoderCls, server.refs.packetEncoderCtor, loginCb);
        if (env->ExceptionCheck()) {
            LogAndClearException(env, JniS(kJ_0376));
            encoder = nullptr;
        }
    }
    if (loginCb)
        env->DeleteLocalRef(loginCb);
    if (encoder) {
        jobject name = env->NewStringUTF("encoder");
        env->CallObjectMethod(pipeline, server.refs.pipeline.addLastMid, name, encoder);
        if (env->ExceptionCheck())
            LogAndClearException(env, JniS(kJ_0377));
        env->DeleteLocalRef(name);
        env->DeleteLocalRef(encoder);
    }

    env->DeleteLocalRef(pipeline);
    LogText(logtext::LT_INCOMING_01);
    } catch (const std::exception& e) {
        LogText(logtext::LT_INITCHANNEL_01, e.what());
        LogAndClearException(env, JniS(kJ_0179));
    } catch (...) {
        LogText(logtext::LT_INITCHANNEL_02);
        LogAndClearException(env, JniS(kJ_0179));
    }
}

void JNICALL Native_BSide_channelActive(JNIEnv* env, jobject, jobject ctx) {
    LogText(logtext::LT_BSERVER_22);
    // v1.3.5.4: B 一连上就把上行字节 handler 挂到 pipeline 最前，
    // 赶在 A 的 decoder 之前，否则 MODUI 点击的负载在解包时就被吞掉了
    try {
        if (!ctx)
            return;
        jobject ch = env->CallObjectMethod(ctx, server.refs.contextChannelMid);
        if (ch && !env->ExceptionCheck()) {
            UplinkHandler_AttachToChannel(env, ch);
            env->DeleteLocalRef(ch);
        } else {
            LogAndClearException(env, JniS(kJ_0378));
            if (ch)
                env->DeleteLocalRef(ch);
        }
    } catch (const std::exception& e) {
        LogText(logtext::LT_UPLINK_03);
        LogAndClearException(env, JniS(kJ_0378));
        (void) e;
    } catch (...) {
        LogText(logtext::LT_UPLINK_03);
        LogAndClearException(env, JniS(kJ_0378));
    }
}

void JNICALL Native_BSide_channelInactive(JNIEnv* env, jobject, jobject ctx) {
    try {
        RuntimeCallback callback;
        if (!callback || server.stopping.load())
            return;
        std::lock_guard<std::recursive_mutex> dispatch(server.dispatchMutex);
        jobject ch = env->CallObjectMethod(ctx, server.refs.contextChannelMid);
        if (!ch || env->ExceptionCheck()) {
            LogAndClearException(env, JniS(kJ_0378));
            if (ch)
                env->DeleteLocalRef(ch);
            return;
        }
        LogText(logtext::LT_BSERVER_23);
        {
            std::lock_guard<std::mutex> l(server.clientMutex);
            bool ownsSession = server.clientChannel && env->IsSameObject(ch, server.clientChannel);
            env->DeleteLocalRef(ch);
            if (!ownsSession)
                return;
            if (server.clientChannel) {
                env->DeleteGlobalRef(server.clientChannel);
                server.clientChannel = nullptr;
            }
            server.clientState.store(ClientState::AwaitHandshake, std::memory_order_release);
        }
        server.bPlayPending = false;
        server.bPlayReady = false;
        server.bFinishSent = false;
        server.handoff.reset();
        clearPendingPackets(env);
        {
            std::lock_guard<std::mutex> gateLock(server.gateMutex);
            server.clientConnected = false;
        }

        if (server.midSession.load(std::memory_order_acquire)) {
            // 恢复 A 的控制权：B 断开后 A 端输入锁必须释放，否则 A 玩家无法操作。
            ReleaseAInputLock();
            LogText(logtext::LT_BSERVER_24);
        } else {

            closeARemoteConnection(env);
        }
    } catch (const std::exception& e) {
        LogText(logtext::LT_CHANNELINACTIVE_01, e.what());
        LogAndClearException(env, JniS(kJ_0181));
    } catch (...) {
        LogText(logtext::LT_CHANNELINACTIVE_02);
        LogAndClearException(env, JniS(kJ_0181));
    }
}

void JNICALL Native_MainThreadGate_run(JNIEnv*, jobject) {
    try {
        std::unique_lock<std::mutex> lock(server.gateMutex);
        server.gateChanged.wait(lock, [] { return server.clientConnected || server.gateCancelled; });
        if (server.gateTasks)
            --server.gateTasks;
        server.gateChanged.notify_all();
        LogText(logtext::LT_DUMP_30, server.clientConnected, server.gateCancelled);
    } catch (...) {
        LogText(logtext::LT_DUMP_31);
    }
}

void JNICALL Native_BSide_channelRead(JNIEnv* env, jobject, jobject ctx, jobject msg) {
    try {
        RuntimeCallback callback;
        if (!callback || server.stopping.load())
            return;
        if (env->PushLocalFrame(32) != JNI_OK) {
            LogAndClearException(env, JniS(kJ_0379));
            return;
        }
        handleClientPacket(env, ctx, msg);
        LogAndClearException(env, JniS(kJ_0182));
        env->PopLocalFrame(nullptr);
    } catch (const std::exception& e) {
        LogText(logtext::LT_CHANNELREAD_01, e.what());
        LogAndClearException(env, JniS(kJ_0182));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->PopLocalFrame(nullptr);
    } catch (...) {
        LogText(logtext::LT_CHANNELREAD_02);
        LogAndClearException(env, JniS(kJ_0182));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->PopLocalFrame(nullptr);
    }
}

bool defineInitClass(JNIEnv* env, jobject mcLoader) {
    if (server.refs.initClass)
        return true;
    std::string simple = GenerateRandomClassName(2, 3);
    std::string internal = MakeInternalName(GetTrampolinePackage(), simple);

    ClassBuilder cb(internal, kInitSuper, 52);
    u2 superInit = cb.methodRef(kInitSuper, JniS(kJ_0007), JniS(kJ_0011));
    std::vector<u1> ctor = {0x2A, 0xB7, u1((superInit >> 8) & 0xFF), u1(superInit & 0xFF), 0xB1};
    cb.addCodedMethod(JniS(kJ_0007), JniS(kJ_0011), ACC_PUBLIC, ctor, 1, 1);
    cb.addNativeMethod("initChannel", kInitChannelDesc, ACC_PUBLIC | ACC_NATIVE);
    std::vector<u1> bytes = cb.build();

    jclass defined = env->DefineClass(internal.c_str(), mcLoader, reinterpret_cast<const jbyte*>(bytes.data()),
                                      static_cast<jsize>(bytes.size()));
    if (!defined) {
        LogAndClearException(env, JniS(kJ_0380));
        return false;
    }
    JNINativeMethod nats[] = {
        {const_cast<char*>(JniS(kJ_0179)), const_cast<char*>(kInitChannelDesc),
         reinterpret_cast<void*>(&Native_ServerInit_initChannel)},
    };
    if (env->RegisterNatives(defined, nats, 1) != 0) {
        LogAndClearException(env, JniS(kJ_0381));
        env->DeleteLocalRef(defined);
        return false;
    }
    server.refs.initCtor = env->GetMethodID(defined, JniS(kJ_0007), JniS(kJ_0011));
    server.refs.initClass = static_cast<jclass>(env->NewGlobalRef(defined));
    env->DeleteLocalRef(defined);
    LogText(logtext::LT_BSERVER_25, internal.c_str());
    return true;
}

bool defineHandlerClass(JNIEnv* env, jobject mcLoader) {
    if (server.refs.handlerClass)
        return true;
    std::string simple = GenerateRandomClassName(2, 3);
    std::string internal = MakeInternalName(GetTrampolinePackage(), simple);

    ClassBuilder cb(internal, kHandlerSuper, 52);
    u2 superInit = cb.methodRef(kHandlerSuper, JniS(kJ_0007), JniS(kJ_0011));
    std::vector<u1> ctor = {0x2A, 0xB7, u1((superInit >> 8) & 0xFF), u1(superInit & 0xFF), 0xB1};
    cb.addCodedMethod(JniS(kJ_0007), JniS(kJ_0011), ACC_PUBLIC, ctor, 1, 1);
    cb.addNativeMethod("channelActive", kChannelActiveDesc, ACC_PUBLIC | ACC_NATIVE);
    cb.addNativeMethod("channelInactive", kChannelInactiveDesc, ACC_PUBLIC | ACC_NATIVE);
    cb.addNativeMethod("channelRead", kChannelReadDesc, ACC_PUBLIC | ACC_NATIVE);
    std::vector<u1> bytes = cb.build();

    jclass defined = env->DefineClass(internal.c_str(), mcLoader, reinterpret_cast<const jbyte*>(bytes.data()),
                                      static_cast<jsize>(bytes.size()));
    if (!defined) {
        LogAndClearException(env, JniS(kJ_0382));
        return false;
    }
    JNINativeMethod nats[] = {
        {const_cast<char*>(JniS(kJ_0180)), const_cast<char*>(kChannelActiveDesc),
         reinterpret_cast<void*>(&Native_BSide_channelActive)},
        {const_cast<char*>(JniS(kJ_0181)), const_cast<char*>(kChannelInactiveDesc),
         reinterpret_cast<void*>(&Native_BSide_channelInactive)},
        {const_cast<char*>(JniS(kJ_0182)), const_cast<char*>(kChannelReadDesc),
         reinterpret_cast<void*>(&Native_BSide_channelRead)},
    };
    if (env->RegisterNatives(defined, nats, 3) != 0) {
        LogAndClearException(env, JniS(kJ_0383));
        env->DeleteLocalRef(defined);
        return false;
    }
    server.refs.handlerCtor = env->GetMethodID(defined, JniS(kJ_0007), JniS(kJ_0011));
    server.refs.handlerClass = static_cast<jclass>(env->NewGlobalRef(defined));
    env->DeleteLocalRef(defined);
    LogText(logtext::LT_BSERVER_26, internal.c_str());
    return true;
}

bool defineMainGateClass(JNIEnv* env, jobject mcLoader) {
    if (server.refs.mainGateClass && server.refs.mainGateCtor)
        return true;

    std::string simple = GenerateRandomClassName(2, 3);
    std::string internal = MakeInternalName(GetTrampolinePackage(), simple);

    ClassBuilder cb(internal, "java/lang/Thread", 52);
    u2 superInit = cb.methodRef(JniS(kJ_0103), JniS(kJ_0007), JniS(kJ_0011));
    std::vector<u1> ctor = {0x2A, 0xB7, u1((superInit >> 8) & 0xFF), u1(superInit & 0xFF), 0xB1};
    cb.addCodedMethod(JniS(kJ_0007), JniS(kJ_0011), ACC_PUBLIC, ctor, 1, 1);
    cb.addNativeMethod(JniS(kJ_0104), JniS(kJ_0011), ACC_PUBLIC | ACC_NATIVE);
    std::vector<u1> bytes = cb.build();

    jclass defined = env->DefineClass(internal.c_str(), mcLoader, reinterpret_cast<const jbyte*>(bytes.data()),
                                      static_cast<jsize>(bytes.size()));
    if (!defined) {
        LogAndClearException(env, JniS(kJ_0384));
        return false;
    }
    JNINativeMethod nats[] = {
        {const_cast<char*>(JniS(kJ_0104)), const_cast<char*>(JniS(kJ_0011)), reinterpret_cast<void*>(&Native_MainThreadGate_run)},
    };
    if (env->RegisterNatives(defined, nats, 1) != 0) {
        LogAndClearException(env, JniS(kJ_0385));
        env->DeleteLocalRef(defined);
        return false;
    }

    server.refs.mainGateCtor = env->GetMethodID(defined, JniS(kJ_0007), JniS(kJ_0011));
    server.refs.mainGateClass = static_cast<jclass>(env->NewGlobalRef(defined));
    env->DeleteLocalRef(defined);
    if (!server.refs.mainGateCtor || !server.refs.mainGateClass) {
        LogAndClearException(env, JniS(kJ_0386));
        return false;
    }
    LogText(logtext::LT_BSERVER_27, internal.c_str());
    return true;
}

bool startLanAnnouncement(JNIEnv* env, jobject mcLoader) {
    // Use Minecraft's own multicast protocol and daemon-thread lifecycle.
    if (env->PushLocalFrame(8) != JNI_OK) {
        LogAndClearException(env, JniS(kJ_0387));
        return false;
    }
    bool started = false;
    jclass pingerCls = loadOrFind(env, mcLoader, "net.minecraft.client.server.LanServerPinger",
                                  "Lnet/minecraft/client/server/LanServerPinger;");
    if (pingerCls && !env->ExceptionCheck()) {
        jmethodID ctor = env->GetMethodID(pingerCls, JniS(kJ_0007), JniS(kJ_0105));
        jmethodID start = nullptr;
        if (ctor && !env->ExceptionCheck())
            start = env->GetMethodID(pingerCls, JniS(kJ_0106), JniS(kJ_0011));
        if (start && !env->ExceptionCheck()) {
            char portText[8];
            std::snprintf(portText, sizeof(portText), "%d", (int)kProxyPort);
            jstring motd = env->NewStringUTF(kLanMotd);
            jstring port = nullptr;
            if (motd && !env->ExceptionCheck())
                port = env->NewStringUTF(portText);
            if (port && !env->ExceptionCheck()) {
                jobject pinger = env->NewObject(pingerCls, ctor, motd, port);
                if (pinger && !env->ExceptionCheck()) {
                    env->CallVoidMethod(pinger, start);
                    started = !env->ExceptionCheck();
                    if (started)
                        server.lanPinger = env->NewGlobalRef(pinger);
                }
            }
        }
    }
    LogAndClearException(env, JniS(kJ_0388));
    env->PopLocalFrame(nullptr);
    if (started)
        LogText(logtext::LT_LAN_01, kLanMotd, (int)kProxyPort);
    else
        LogText(logtext::LT_LAN_02);
    return started;
}

bool bindServer(JNIEnv* env, jobject mcLoader) {
    LogText(logtext::LT_BSERVER_28);
    jclass elgCls =
        loadOrFind(env, mcLoader, "io.netty.channel.nio.NioEventLoopGroup", "Lio/netty/channel/nio/NioEventLoopGroup;");
    jclass sbCls =
        loadOrFind(env, mcLoader, "io.netty.bootstrap.ServerBootstrap", "Lio/netty/bootstrap/ServerBootstrap;");
    jclass sscCls = loadOrFind(env, mcLoader, "io.netty.channel.socket.nio.NioServerSocketChannel",
                               "Lio/netty/channel/socket/nio/NioServerSocketChannel;");
    jclass isaCls = env->FindClass("java/net/InetSocketAddress");
    if (!elgCls || !sbCls || !sscCls || !isaCls) {
        LogText(logtext::LT_BSERVER_29,
              elgCls ? 1 : 0, sbCls ? 1 : 0, sscCls ? 1 : 0, isaCls ? 1 : 0);
        return false;
    }
    // v1.1.6.3: 绑定中途失败必须把已占用的监听端口与已创建的 EventLoopGroup 一起回收。
    auto abortBind = [&](const char* why) -> bool {
        LogAndClearException(env, why);
        if (server.listener) {
            if (server.refs.channel.closeMid) {
                jobject cf = env->CallObjectMethod(server.listener, server.refs.channel.closeMid);
                if (cf) {
                    jclass cfCls = env->GetObjectClass(cf);
                    jmethodID syncMid = env->GetMethodID(cfCls, JniS(kJ_0107), JniS(kJ_0031));
                    if (syncMid && !env->ExceptionCheck())
                        env->CallObjectMethod(cf, syncMid);
                    env->ExceptionClear();
                    env->DeleteLocalRef(cfCls);
                    env->DeleteLocalRef(cf);
                } else {
                    env->ExceptionClear();
                }
            }
            env->DeleteGlobalRef(server.listener);
            server.listener = nullptr;
        }
        if (server.eventLoop) {
            jclass elCls = env->GetObjectClass(server.eventLoop);
            jmethodID shutdown =
                elCls ? env->GetMethodID(elCls, JniS(kJ_0108), JniS(kJ_0109)) : nullptr;
            if (shutdown && !env->ExceptionCheck())
                env->CallObjectMethod(server.eventLoop, shutdown);
            env->ExceptionClear();
            if (elCls)
                env->DeleteLocalRef(elCls);
            env->DeleteGlobalRef(server.eventLoop);
            server.eventLoop = nullptr;
        }
        return false;
    };

    LogText(logtext::LT_BSERVER_30);
    jobject elg = env->NewObject(elgCls, env->GetMethodID(elgCls, JniS(kJ_0007), JniS(kJ_0011)));
    if (env->ExceptionCheck()) {
        return abortBind("NioELG");
    }
    server.eventLoop = env->NewGlobalRef(elg);
    if (!server.eventLoop)
        return false;

    jobject sb = env->NewObject(sbCls, env->GetMethodID(sbCls, JniS(kJ_0007), JniS(kJ_0011)));
    env->CallObjectMethod(
        sb, env->GetMethodID(sbCls, JniS(kJ_0110), JniS(kJ_0111)),
        elg);
    env->CallObjectMethod(
        sb, env->GetMethodID(sbCls, JniS(kJ_0032), JniS(kJ_0112)), sscCls);
    jobject init = env->NewObject(server.refs.initClass, server.refs.initCtor);
    env->CallObjectMethod(sb,
                          env->GetMethodID(sbCls, JniS(kJ_0113),
                                           JniS(kJ_0114)),
                          init);
    env->DeleteLocalRef(init);

    jstring host = env->NewStringUTF("0.0.0.0");
    jobject isa =
        env->NewObject(isaCls, env->GetMethodID(isaCls, JniS(kJ_0007), JniS(kJ_0115)), host, kProxyPort);
    env->DeleteLocalRef(host);

    jobject future = env->CallObjectMethod(
        sb, env->GetMethodID(sbCls, JniS(kJ_0116), JniS(kJ_0117)), isa);
    env->DeleteLocalRef(isa);
    if (env->ExceptionCheck()) {
        // v1.2.8.9: 原来这里直接 return false，eventLoop 的 global ref 和已占用的
        // 监听端口都不回收，下次绑定直接撞端口。改走 abortBind。
        return abortBind("bind/bootstrap");
    }
    if (!future)
        return abortBind("bind/future");
    if (future) {
        jclass fCls = env->GetObjectClass(future);
        jobject listener =
            env->CallObjectMethod(future, env->GetMethodID(fCls, JniS(kJ_0032), JniS(kJ_0033)));
        if (listener && !env->ExceptionCheck()) {
            server.listener = env->NewGlobalRef(listener);
            env->DeleteLocalRef(listener);
        }
        if (env->ExceptionCheck() || !server.listener)
            return abortBind("bind/listener");
        env->CallObjectMethod(future, env->GetMethodID(fCls, JniS(kJ_0107), JniS(kJ_0031)));
        if (env->ExceptionCheck()) {
            return abortBind("bind-sync");
        }
        env->DeleteLocalRef(fCls);
        env->DeleteLocalRef(future);
    }
    env->DeleteLocalRef(sb);
    env->DeleteLocalRef(elg);
    LogText(logtext::LT_BSERVER_31);
    return true;
}

} // namespace proxy_server

// =========================================================================
//  原 b_server\login.cpp
// =========================================================================
// login.cpp — 快照抓取 / 登录重建 / completeLogin / finishBLogin




// forwarding.cpp 提供：反射 dump 包字段（快照写口诊断用）
void DumpPacketFields(JNIEnv* env, jobject packet, const char* tag);

namespace proxy_server {

bool beginSnapshot(JNIEnv* env) {
    // Try to grab the dispatch lock, but degrade gracefully if A's inbound
    // stream holds it continuously: the render thread must never be starved
    // waiting for this lock (that froze A and timed B out).
    std::unique_lock<std::recursive_mutex> lock(server.dispatchMutex, std::defer_lock);
    for (int i = 0; i < 20 && !lock.try_lock(); ++i)
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
    if (lock.owns_lock()) {
        clearPendingPackets(env);
        LogText(logtext::LT_SNAPSHOT_01);
    } else {
        LogText(logtext::LT_SNAPSHOT_02);
    }
    if (server.stopping.load() || server.handoff.state() != LoginHandoff::State::Capturing)
        return JNI_FALSE;
    return JNI_TRUE;
}

void writeToB(JNIEnv* env, jobject packet) {
    // 透明转发：不在此过滤任何包，包转换/过滤由 B 端 Mod 与 ViaFabricPlus 容错负责。
    jobject ch;
    {
        std::lock_guard<std::mutex> l(server.clientMutex);
        ch = server.clientChannel ? env->NewLocalRef(server.clientChannel) : nullptr;
    }
    if (!ch)
        return;
    env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, packet);
    if (env->ExceptionCheck())
        LogAndClearException(env, JniS(kJ_0024));
    env->DeleteLocalRef(ch);
}

bool uuidToBytes(JNIEnv* env, jobject uuid, unsigned char out[16]) {
    if (!uuid || !server.refs.uuidGetMsbMid || !server.refs.uuidGetLsbMid)
        return false;
    jlong msb = env->CallLongMethod(uuid, server.refs.uuidGetMsbMid);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    jlong lsb = env->CallLongMethod(uuid, server.refs.uuidGetLsbMid);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    for (int i = 0; i < 8; ++i)
        out[i] = (unsigned char)((msb >> ((7 - i) * 8)) & 0xFF);
    for (int i = 0; i < 8; ++i)
        out[8 + i] = (unsigned char)((lsb >> ((7 - i) * 8)) & 0xFF);
    return true;
}

void ensureARealUuid(JNIEnv* env) {
    if (server.aPlayer.ready && server.aPlayer.name)
        return;
    if (!server.refs.minecraftCls || !server.refs.mcGetInstanceMid || !server.refs.mcGetUserMid)
        return;
    jobject mc = env->CallStaticObjectMethod(server.refs.minecraftCls, server.refs.mcGetInstanceMid);
    if (!mc || env->ExceptionCheck()) {
        env->ExceptionClear();
        return;
    }
    jobject user = env->CallObjectMethod(mc, server.refs.mcGetUserMid);
    env->DeleteLocalRef(mc);
    if (!user || env->ExceptionCheck()) {
        env->ExceptionClear();
        return;
    }

    if (!server.aPlayer.ready && server.refs.userGetProfileIdMid) {
        jobject uuid = env->CallObjectMethod(user, server.refs.userGetProfileIdMid);
        if (uuid && !env->ExceptionCheck()) {
            unsigned char bytes[16];
            if (uuidToBytes(env, uuid, bytes)) {
                server.aPlayer.uuid = env->NewGlobalRef(uuid);
                std::memcpy(server.aPlayer.uuidBytes, bytes, 16);
                server.aPlayer.ready = true;
                LogText(logtext::LT_MIRROR_02);
            }
            env->DeleteLocalRef(uuid);
        } else if (env->ExceptionCheck())
            env->ExceptionClear();
    }
    if (!server.aPlayer.name && server.refs.userGetGameProfileMid && server.refs.gameProfileGetNameMid) {
        jobject profile = env->CallObjectMethod(user, server.refs.userGetGameProfileMid);
        if (profile && !env->ExceptionCheck()) {
            jstring nm = (jstring)env->CallObjectMethod(profile, server.refs.gameProfileGetNameMid);
            if (nm && !env->ExceptionCheck()) {
                server.aPlayer.name = (jstring)env->NewGlobalRef(nm);
                const char* utf = env->GetStringUTFChars(nm, nullptr);
                LogText(logtext::LT_TEAM_01, utf ? utf : "?");
                if (utf)
                    env->ReleaseStringUTFChars(nm, utf);
                env->DeleteLocalRef(nm);
            } else if (env->ExceptionCheck())
                env->ExceptionClear();
            env->DeleteLocalRef(profile);
        } else if (env->ExceptionCheck())
            env->ExceptionClear();
    }
    env->DeleteLocalRef(user);
}

// 1.21.8 object-level PlayerInfoUpdate for B's own TAB entry:
void sendSelfInfoToB(JNIEnv* env, jobject offlineUuid, jstring name) {
    // v1.0.2.1: 网易魔改 PlayerInfoUpdate codec 把原版 Entry cast 成 ServerPlayer 必失败
    // （ClassCastException 弹窗实锤）。先跳过推送让 B 能进入世界；
    // B 自己的 TAB 条目后续用原版手工字节方案恢复。
    (void)env; (void)offlineUuid; (void)name;
    LogText(logtext::LT_SELF_01);
}

// v1.0.1.3: 1.21.8 的 Minecraft Connection 默认写缓冲水位 ~3MB/6MB（1.20.1 没有）。
// 快照 burst 会撑爆水位导致 write future failed + CLOSE_ON_FAILURE。把 B channel
// 的水位提到 512MB/1GB，并在写包循环中分批 flush。
static void raiseBWriteWatermark(JNIEnv* env, jobject ch) {
    if (!ch || env->ExceptionCheck())
        return;
    jclass chCls = env->GetObjectClass(ch);
    if (!chCls)
        return;
    jmethodID configMid = env->GetMethodID(chCls, JniS(kJ_0028), JniS(kJ_0029));
    if (!configMid) {
        env->DeleteLocalRef(chCls);
        LogAndClearException(env, JniS(kJ_0389));
        return;
    }
    jobject config = env->CallObjectMethod(ch, configMid);
    env->DeleteLocalRef(chCls);
    if (!config) {
        LogAndClearException(env, JniS(kJ_0390));
        return;
    }
    jclass configCls = env->GetObjectClass(config);
    jmethodID setMid = configCls
                           ? env->GetMethodID(configCls, JniS(kJ_0118),
                                              JniS(kJ_0119))
                           : nullptr;
    if (setMid) {
        jclass waterCls = env->FindClass("io/netty/channel/WriteBufferWaterMark");
        jmethodID ctor = waterCls ? env->GetMethodID(waterCls, JniS(kJ_0007), JniS(kJ_0120)) : nullptr;
        if (ctor) {
            jobject mark = env->NewObject(waterCls, ctor, (jint)536870912, (jint)1073741824); // 512MB/1GB
            if (mark) {
                env->CallObjectMethod(config, setMid, mark);
                env->DeleteLocalRef(mark);
                if (!env->ExceptionCheck())
                    LogText(logtext::LT_MID_LOGIN_04);
            }
        }
    }
    LogAndClearException(env, JniS(kJ_0391));
    if (configCls)
        env->DeleteLocalRef(configCls);
    env->DeleteLocalRef(config);
}

static void flushBChannel(JNIEnv* env, jobject ch) {
    if (!ch || env->ExceptionCheck())
        return;
    jclass type = env->GetObjectClass(ch);
    jmethodID flush = type ? env->GetMethodID(type, JniS(kJ_0121), JniS(kJ_0033)) : nullptr;
    if (flush)
        env->CallObjectMethod(ch, flush);
    if (type)
        env->DeleteLocalRef(type);
    LogAndClearException(env, JniS(kJ_0392));
}

static void dumpPacketTypesDeep(JNIEnv* env, jobject obj, const char* tag, int depth) {
    if (!obj || depth <= 0 || env->ExceptionCheck())
        return;
    jclass classCls = env->FindClass("java/lang/Class");
    jclass fieldCls = env->FindClass("java/lang/reflect/Field");
    jclass mapCls = env->FindClass("java/util/Map");
    jclass collCls = env->FindClass("java/util/Collection");
    if (!classCls || !fieldCls || !mapCls || !collCls) {
        LogAndClearException(env, JniS(kJ_0393));
        if (classCls) env->DeleteLocalRef(classCls);
        if (fieldCls) env->DeleteLocalRef(fieldCls);
        if (mapCls) env->DeleteLocalRef(mapCls);
        if (collCls) env->DeleteLocalRef(collCls);
        return;
    }
    jmethodID getDeclaredFields = env->GetMethodID(classCls, JniS(kJ_0122), JniS(kJ_0123));
    jmethodID fieldGetName = env->GetMethodID(fieldCls, JniS(kJ_0054), JniS(kJ_0055));
    jmethodID fieldSetAccessible = env->GetMethodID(fieldCls, JniS(kJ_0124), JniS(kJ_0125));
    jmethodID fieldGet = env->GetMethodID(fieldCls, JniS(kJ_0047), JniS(kJ_0102));
    // v1.2.8.9: 原写法把 FindClass 的返回值直接当参数传进去，local ref 没人删。
    // 本函数是递归的，每层漏几个，深一点就把 local ref 表撑满。
    jclass objectCls = env->FindClass(JniS(kJ_0126));
    jmethodID objToString = objectCls ? env->GetMethodID(objectCls, JniS(kJ_0127), JniS(kJ_0055)) : nullptr;
    if (objectCls) env->DeleteLocalRef(objectCls);
    if (!getDeclaredFields || !fieldGetName || !fieldSetAccessible || !fieldGet || !objToString) {
        LogAndClearException(env, JniS(kJ_0394));
        env->DeleteLocalRef(classCls);
        env->DeleteLocalRef(fieldCls);
        env->DeleteLocalRef(mapCls);
        env->DeleteLocalRef(collCls);
        return;
    }
    jclass objCls = env->GetObjectClass(obj);
    jobjectArray fields = (jobjectArray)env->CallObjectMethod(objCls, getDeclaredFields);
    env->DeleteLocalRef(objCls);
    if (!fields) {
        LogAndClearException(env, JniS(kJ_0395));
        env->DeleteLocalRef(classCls);
        env->DeleteLocalRef(fieldCls);
        env->DeleteLocalRef(mapCls);
        env->DeleteLocalRef(collCls);
        return;
    }
    int n = env->GetArrayLength(fields);
    for (int i = 0; i < n; ++i) {
        jobject field = env->GetObjectArrayElement(fields, i);
        if (!field)
            continue;
        env->CallVoidMethod(field, fieldSetAccessible, JNI_TRUE);
        jstring fname = (jstring)env->CallObjectMethod(field, fieldGetName);
        const char* fnameC = fname ? env->GetStringUTFChars(fname, nullptr) : "?";
        jobject value = env->CallObjectMethod(field, fieldGet, obj);
        bool isMap = value && env->IsInstanceOf(value, mapCls) == JNI_TRUE;
        bool isColl = value && env->IsInstanceOf(value, collCls) == JNI_TRUE;
        if (isMap) {
            LogText(logtext::LT_DUMP_23, tag, fnameC ? fnameC : "?");
            jmethodID entrySetMid = env->GetMethodID(mapCls, JniS(kJ_0128), JniS(kJ_0129));
            jobject es = entrySetMid ? env->CallObjectMethod(value, entrySetMid) : nullptr;
            if (es) {
                jclass setCls = env->FindClass(JniS(kJ_0130));
                jmethodID toArrayMid =
                    setCls ? env->GetMethodID(setCls, JniS(kJ_0131), JniS(kJ_0134)) : nullptr;
                if (setCls) env->DeleteLocalRef(setCls);
                jobjectArray arr = toArrayMid ? (jobjectArray)env->CallObjectMethod(es, toArrayMid) : nullptr;
                if (arr) {
                    int kn = env->GetArrayLength(arr);
                    if (kn > 120) kn = 120;
                    for (int k = 0; k < kn; ++k) {
                        jobject entry = env->GetObjectArrayElement(arr, k);
                        if (!entry)
                            continue;
                        jclass entryCls = env->GetObjectClass(entry);
                        jmethodID getKey = env->GetMethodID(entryCls, JniS(kJ_0132), JniS(kJ_0098));
                        jmethodID getVal = env->GetMethodID(entryCls, JniS(kJ_0133), JniS(kJ_0098));
                        jobject key = getKey ? env->CallObjectMethod(entry, getKey) : nullptr;
                        jobject val = getVal ? env->CallObjectMethod(entry, getVal) : nullptr;
                        jstring ks = key ? (jstring)env->CallObjectMethod(key, objToString) : nullptr;
                        jstring vs = val ? (jstring)env->CallObjectMethod(val, objToString) : nullptr;
                        const char* kc = ks ? env->GetStringUTFChars(ks, nullptr) : "?";
                        const char* vc = vs ? env->GetStringUTFChars(vs, nullptr) : "?";
                        LogText(logtext::LT_DUMP_24, tag, kc, vc);
                        if (ks) { env->ReleaseStringUTFChars(ks, kc); env->DeleteLocalRef(ks); }
                        if (vs) { env->ReleaseStringUTFChars(vs, vc); env->DeleteLocalRef(vs); }
                        if (key) env->DeleteLocalRef(key);
                        if (val) env->DeleteLocalRef(val);
                        if (entryCls) env->DeleteLocalRef(entryCls);
                        env->DeleteLocalRef(entry);
                    }
                    env->DeleteLocalRef(arr);
                }
                env->DeleteLocalRef(es);
            }
        } else if (isColl) {
            LogText(logtext::LT_DUMP_25, tag, fnameC ? fnameC : "?");
            jmethodID toArrayMid = env->GetMethodID(collCls, JniS(kJ_0131), JniS(kJ_0134));
            jobjectArray arr = toArrayMid ? (jobjectArray)env->CallObjectMethod(value, toArrayMid) : nullptr;
            if (arr) {
                int kn = env->GetArrayLength(arr);
                if (kn > 120) kn = 120;
                for (int k = 0; k < kn; ++k) {
                    jobject elem = env->GetObjectArrayElement(arr, k);
                    if (!elem)
                        continue;
                    jstring es = (jstring)env->CallObjectMethod(elem, objToString);
                    if (es) {
                        const char* ec = env->GetStringUTFChars(es, nullptr);
                        LogText(logtext::LT_DUMP_26, tag, k, ec ? ec : "?");
                        if (ec) env->ReleaseStringUTFChars(es, ec);
                        env->DeleteLocalRef(es);
                    }
                    env->DeleteLocalRef(elem);
                }
                env->DeleteLocalRef(arr);
            }
        } else if (value) {
            jclass valCls = env->GetObjectClass(value);
            jstring tname = valCls ? (jstring)env->CallObjectMethod(valCls, objToString) : nullptr;
            if (valCls) env->DeleteLocalRef(valCls);
            const char* tc = tname ? env->GetStringUTFChars(tname, nullptr) : "";
            std::string ts = tc ? tc : "";
            if (ts.find("IdDispatchCodec") != std::string::npos ||
                ts.find("PacketSet") != std::string::npos ||
                ts.find("ProtocolInfo") != std::string::npos ||
                ts.find("Int2") != std::string::npos ||
                ts.find("Map") != std::string::npos ||
                ts.find("List") != std::string::npos ||
                ts.find("Set") != std::string::npos) {
                LogText(logtext::LT_DUMP_27, tag, fnameC ? fnameC : "?", ts.c_str());
                dumpPacketTypesDeep(env, value, tag, depth - 1);
            } else {
                LogText(logtext::LT_DUMP_28, tag, fnameC ? fnameC : "?", ts.c_str());
            }
            if (tname) { env->ReleaseStringUTFChars(tname, tc); env->DeleteLocalRef(tname); }
        } else {
            LogText(logtext::LT_DUMP_29, tag, fnameC ? fnameC : "?");
        }
        if (fnameC) { env->ReleaseStringUTFChars(fname, fnameC); env->DeleteLocalRef(fname); }
        if (value) env->DeleteLocalRef(value);
        env->DeleteLocalRef(field);
    }
    env->DeleteLocalRef(fields);
    env->DeleteLocalRef(classCls);
    env->DeleteLocalRef(fieldCls);
    env->DeleteLocalRef(mapCls);
    env->DeleteLocalRef(collCls);
    LogAndClearException(env, JniS(kJ_0396));
}

bool reconstructAndSendLoginToB(JNIEnv* env, jobject ch) {
    // v1.0.1.2: Phase1（协议切换 switchBProtocol）可能在 Netty 线程留下 pending
    // JNI 异常，导致下方 env->ExceptionCheck() 误判快照失败（实测日志：快照 521 包
    // 完整走完，却 reconstruction failed）。先清残留异常并打日志确认。
    if (env->ExceptionCheck())
        LogAndClearException(env, JniS(kJ_0397));
    jobject mc = env->CallStaticObjectMethod(server.refs.minecraftCls, server.refs.mcGetInstanceMid);
    jobject target;
    {
        std::lock_guard<std::mutex> lock(server.targetMutex);
        target = server.targetConnection ? env->NewLocalRef(server.targetConnection) : nullptr;
    }
    if (!mc || !target || env->ExceptionCheck()) {
        if (mc)
            env->DeleteLocalRef(mc);
        if (target)
            env->DeleteLocalRef(target);
        LogText(logtext::LT_MID_LOGIN_05, (void*)mc, (void*)target);
        LogAndClearException(env, JniS(kJ_0398));
        return false;
    }
    {
        std::lock_guard<std::recursive_mutex> lock(server.dispatchMutex);
        clearPendingPackets(env);
        server.handoff.begin();
        server.clientState.store(ClientState::Syncing, std::memory_order_release);
    }
    auto started = std::chrono::steady_clock::now();
    std::vector<jobject> packets;
    bool captured = CaptureWorldSnapshot(env, mc, target, beginSnapshot, packets);
    env->DeleteLocalRef(mc);
    env->DeleteLocalRef(target);
    if (!captured) {
        LogText(logtext::LT_MID_LOGIN_06);
        LogAndClearException(env, JniS(kJ_0399));
        for (jobject packet : packets)
            env->DeleteGlobalRef(packet);
        return false;
    }
    if (env->ExceptionCheck()) {
        LogText(logtext::LT_MID_LOGIN_07);
        LogAndClearException(env, JniS(kJ_0399));
        for (jobject packet : packets)
            env->DeleteGlobalRef(packet);
        return false;
    }
    auto lockWaitStart = std::chrono::steady_clock::now();
    std::lock_guard<std::recursive_mutex> lock(server.dispatchMutex);
    auto lockWaitMs = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - lockWaitStart)
                          .count();
    if (lockWaitMs > 50)
        LogText(logtext::LT_MID_LOGIN_08, (long long)lockWaitMs);
    // v1.0.1.2: 只要求 handoff 未失败（快照期间状态可能已被推进到 AwaitingAck，
    // 严格等于 Capturing 会导致快照成功后误判失败）。
    bool ok = !server.stopping.load() && server.handoff.state() != LoginHandoff::State::Failed;
    // v1.0.1.3: 1.21.8 的 Connection 默认写缓冲水位 ~3MB/6MB（1.20.1 没有水位）。
    // 快照一次 write 几十 MB 不 flush 会撑爆水位 → future failed → CLOSE_ON_FAILURE。
    // 先把 B channel 的水位提到 512MB/1GB，再分批 flush，双保险。
    raiseBWriteWatermark(env, ch);
    const size_t count = packets.size();
    size_t written = 0;
    auto writeStart = std::chrono::steady_clock::now();
    // v1.0.2.3: 写包看门狗,网易端某包可能永久卡 JNI 调用（Render 线程）。
    // 超时 15s 中止剩余写包，宁可 B 少收 chunk 也不让 A 永久卡死。
    auto writeDeadline = std::chrono::steady_clock::now() + std::chrono::seconds(15);
    for (jobject packet : packets) {
        if (ok) {
            if (std::chrono::steady_clock::now() > writeDeadline) {
                LogText(logtext::LT_MID_LOGIN_09,
                      written, count,
                      (long long)std::chrono::duration_cast<std::chrono::milliseconds>(
                          std::chrono::steady_clock::now() - writeStart)
                          .count());
                ok = false;
                break;
            }
            jobject outgoing = nullptr;
            ok = prepareTeamPacket(env, packet, outgoing);
            if (ok && outgoing) {
                ok = WriteSnapshotPacket(env, ch, outgoing);
                if (!ok)
                    LogText(logtext::LT_MID_LOGIN_10,
                          written, count,
                          (long long)std::chrono::duration_cast<std::chrono::milliseconds>(
                              std::chrono::steady_clock::now() - writeStart)
                              .count());
            }
            if (outgoing) env->DeleteLocalRef(outgoing);
            ++written;
            if ((written % 25) == 0)
                LogText(logtext::LT_MID_LOGIN_11, written, count,
                      (long long)std::chrono::duration_cast<std::chrono::milliseconds>(
                          std::chrono::steady_clock::now() - writeStart)
                          .count());
            // v1.0.1.4: 每包都 flush,B 端 30s 读超时，快照不能憋在本地缓冲。
            if (ok)
                flushBChannel(env, ch);
        }
        env->DeleteGlobalRef(packet);
    }
    if (ok)
        flushBChannel(env, ch);
    // v1.0.2.7: 曾经在此无条件 dump A 的完整 clientbound 包 ID 表（999 包），
    // 每次快照刷上千行日志,已按用户要求移除。仅失败路径保留少量诊断 dump。
    if (!ok) {
        LogText(logtext::LT_MID_LOGIN_12,
              (int)server.stopping.load(), (int)server.handoff.state());
        LogAndClearException(env, JniS(kJ_0400));
        if (server.refs.playServerboundProto)
            dumpPacketTypesDeep(env, server.refs.playServerboundProto, "B-enc-proto", 3);
        if (server.refs.playClientboundProto)
            dumpPacketTypesDeep(env, server.refs.playClientboundProto, "B-dec-proto", 3);
        clearPendingPackets(env);
        server.handoff.fail();
        return false;
    }
    LogText(logtext::LT_MID_LOGIN_13, (int)count,
          (long long)std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - started)
              .count());
    return true;
}

void completeLogin(JNIEnv* env, jobject hello) {

    if (!server.refs.helloPacketNameFid) {
        LogText(logtext::LT_LOGIN_03);
        return;
    }
    jstring jname = (jstring)env->GetObjectField(hello, server.refs.helloPacketNameFid);
    if (!jname) {
        LogText(logtext::LT_LOGIN_04);
        return;
    }
    const char* utfName = env->GetStringUTFChars(jname, nullptr);
    LogText(logtext::LT_LOGIN_05, utfName ? utfName : "?");

    std::string composite = std::string("OfflinePlayer:") + (utfName ? utfName : "");
    if (utfName)
        env->ReleaseStringUTFChars(jname, utfName);
    jbyteArray arr = env->NewByteArray((jsize)composite.size());
    env->SetByteArrayRegion(arr, 0, (jsize)composite.size(), reinterpret_cast<const jbyte*>(composite.data()));
    jobject uuid = env->CallStaticObjectMethod(server.refs.uuidCls, server.refs.uuidNameUuidFromBytesMid, arr);
    env->DeleteLocalRef(arr);
    if (!uuid || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0401));
        env->DeleteLocalRef(jname);
        return;
    }
    LogText(logtext::LT_LOGIN_06);

    if (!server.refs.gameProfileCtor) {
        LogText(logtext::LT_LOGIN_07);
        env->DeleteLocalRef(uuid);
        env->DeleteLocalRef(jname);
        return;
    }
    jobject profile = env->NewObject(server.refs.gameProfileCls, server.refs.gameProfileCtor, uuid, jname);
    if (!profile || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0402));
        env->DeleteLocalRef(uuid);
        env->DeleteLocalRef(jname);
        return;
    }

    if (!server.refs.loginFinishedPacketCtor) {
        LogText(logtext::LT_LOGIN_08);
        env->DeleteLocalRef(profile);
        env->DeleteLocalRef(uuid);
        env->DeleteLocalRef(jname);
        return;
    }
    jobject lfp = env->NewObject(server.refs.loginFinishedPacketCls, server.refs.loginFinishedPacketCtor, profile);
    env->DeleteLocalRef(profile);
    if (!lfp || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0403));
        return;
    }

    writeToB(env, lfp);
    env->DeleteLocalRef(lfp);
    LogText(logtext::LT_LOGIN_09);

    {
        std::lock_guard<std::recursive_mutex> dispatch(server.dispatchMutex);
        server.teams = TeamState{};
        if (server.bPlayer.name) env->DeleteGlobalRef(server.bPlayer.name);
        server.bPlayer.name = static_cast<jstring>(env->NewGlobalRef(jname));
        if (server.bPlayer.profile) {
            env->DeleteGlobalRef(server.bPlayer.profile);
            server.bPlayer.profile = nullptr;
        }
        jobject bProfile = env->NewObject(server.refs.gameProfileCls, server.refs.gameProfileCtor, uuid, jname);
        if (bProfile && !env->ExceptionCheck())
            server.bPlayer.profile = env->NewGlobalRef(bProfile);
        if (bProfile)
            env->DeleteLocalRef(bProfile);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        ensureARealUuid(env);
    }

    unsigned char bBytes[16];
    if (uuidToBytes(env, uuid, bBytes)) {
        std::memcpy(server.bPlayer.uuidBytes, bBytes, 16);
        server.bPlayer.ready = true;
    }

    if (server.bPlayer.uuid)
        env->DeleteGlobalRef(server.bPlayer.uuid);
    server.bPlayer.uuid = env->NewGlobalRef(uuid);

    env->DeleteLocalRef(uuid);
    env->DeleteLocalRef(jname);

    // 1.21.8: the client replies ServerboundLoginAcknowledgedPacket, which
    // handleClientPacket answers by entering CONFIGURATION; ServerboundFinishConfigurationPacket
    // then drives finishBLogin into PLAY.
    LogText(logtext::LT_LOGIN_10);
}

// Runs when B's client sends ServerboundFinishConfigurationPacket.
// The channel is B's. Locking is per-phase: the mid-session snapshot must run
// WITHOUT holding dispatchMutex, because CaptureWorldSnapshot waits (up to 15s)
// for a snapshot thread whose boundary acquires that same lock - holding it
// here deadlocks B's login for the full timeout.
void finishBLogin(JNIEnv* env, jobject ch) {
    if (server.stopping.load())
        return;

    // Phase 1 (locked): protocol switch and state flags.
    bool reconstructNeeded = false;
    {
        std::lock_guard<std::recursive_mutex> lock(server.dispatchMutex);
        // B just declared its own configuration complete; acknowledge it with
        if (!server.bFinishSent && server.refs.finishConfigInstance) {
            jobject finish = env->NewLocalRef(server.refs.finishConfigInstance);
            if (finish) {
                env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, finish);
                if (env->ExceptionCheck())
                    LogAndClearException(env, JniS(kJ_0404));
                env->DeleteLocalRef(finish);
                server.bFinishSent = true;
            }
        }
        if (!ensureBPlayProtocols(env) || !server.refs.playServerboundProto || !server.refs.playClientboundProto) {
            // B-first mode: A has not reached PLAY yet. Hold B in CONFIGURATION codecs
            // and switch when A's first PLAY packet arrives (BServer_ForwardToB).
            server.bPlayPending = true;
            server.bPlayReady = false;
            LogText(logtext::LT_LOGIN_11);
        } else {
            // v1.0.1.9: 同 forwarding.cpp,提取方向与变量名相反，B decoder=serverbound
            // 装 playClientboundProto，B encoder=clientbound 装 playServerboundProto。
            switchBProtocol(env, ch, server.refs.playClientboundProto, server.refs.playServerboundProto);
            server.bPlayPending = false;
            server.bPlayReady = true;
            LogText(logtext::LT_LOGIN_12);
        }
        reconstructNeeded = server.midSession.load(std::memory_order_acquire);
    }

    // Phase 2 (unlocked): rebuild B's login from A's live state. This is the
    // only long-waiting section and must not hold dispatchMutex.
    if (reconstructNeeded) {
        LogText(logtext::LT_LOGIN_13);
        if (!reconstructAndSendLoginToB(env, ch)) {
            LogText(logtext::LT_MID_LOGIN_14);
            {
                std::lock_guard<std::recursive_mutex> lock(server.dispatchMutex);
                env->CallObjectMethod(ch, server.refs.channel.closeMid);
                if (env->ExceptionCheck())
                    LogAndClearException(env, JniS(kJ_0405));
            }
            return;
        }
    }

    // Phase 3 (locked): continuation after the snapshot.
    std::lock_guard<std::recursive_mutex> lock(server.dispatchMutex);
    if (server.bPlayReady) {
        // B's own TAB entry (A's skin). Deferred when A was not yet in PLAY.
        sendSelfInfoToB(env, server.bPlayer.uuid, server.bPlayer.name);
    }

    if (server.midSession.load(std::memory_order_acquire)) {
        if (server.stopping.load())
            return;
        if (!server.handoff.snapshotSent()) {
            server.handoff.fail();
            BServer_CheckLoginTimeout(env);
            return;
        }
        server.clientState.store(ClientState::AwaitReady, std::memory_order_release);
        std::vector<jobject> pending;
        pending.swap(server.pendingPackets);
        // v1.0.7.5: 快照 flush 日志聚合统计,原 per-packet 类名日志在
        std::unordered_map<std::string, int> flushCount;
        const size_t flushTotal = pending.size();
        auto flushStart = std::chrono::steady_clock::now();
        int flushedN = 0;
        for (jobject packet : pending) {
            // 兜底：flush 阶段同样不能被 A 的高频包拖死，超 3s 直接截断，
            // 保证后面的 position 包一定发得出去。
            if (std::chrono::duration_cast<std::chrono::milliseconds>(
                    std::chrono::steady_clock::now() - flushStart).count() > 3000) {
                LogText(logtext::LT_MID_LOGIN_21, flushedN, (int)flushTotal);
                env->DeleteGlobalRef(packet);
                continue;
            }
            std::string pcls = JniClassName(env, packet);
            flushCount[pcls.substr(0, 80)]++;
            BServer_ForwardToB(env, packet);
            env->DeleteGlobalRef(packet);
            ++flushedN;
        }
        if (flushTotal > 0) {
            std::string summary;
            size_t shown = 0;
            for (auto& kv : flushCount) {
                summary += kv.first + " x" + std::to_string(kv.second);
                if (++shown < flushCount.size())
                    summary += ", ";
                if (shown >= 8) {
                    summary += ", ...(共" + std::to_string(flushCount.size()) + "种)";
                    break;
                }
            }
            LogText(logtext::LT_MID_LOGIN_15, flushTotal, summary.c_str());
        }
        // v1.3.1.15: raw position/gameevent 必须写在"本次 finishBLogin 的 ch"上。
        // 原来从 server.clientChannel 全局取，重连一轮后它可能还指着上一轮的死连接：
        // writeAndFlush future 照样成功，字节进黑洞，B 端永远回不了 accept。
        jobject channel = ch ? env->NewLocalRef(ch) : nullptr;
        LogText(logtext::LT_MID_LOGIN_24, (void*)ch, (void*)server.clientChannel);
        if (channel) {
            // v1.1.7.6: 快照最后补一条原版 position（0x41）。B 收到后才会回
            // ServerboundAcceptTeleportation(-2147483647)，handoff 才能从
            // AwaitingAck 迁到 Active；否则 20 秒看门狗必踢 B（地形刚加载就断）。
            {
                jdouble px = 0.0, py = 0.0, pz = 0.0;
                jfloat pyaw = 0.0f, ppitch = 0.0f;
                WorldGetLastPlayerPos(&px, &py, &pz, &pyaw, &ppitch);
                // v1.1.8.0: 先补 game_state_change(level_chunks_load_start)，再补 position。
                // 前者是 1.21.11 关掉"加载地形中"的必要条件（LevelLoadStatusManager→完成态）。
                // 连发多轮 + 分轮延时：login 刚切到 play 表那一瞬 B 的 decoder 可能还
                // 在旧表上，会把 position 当越界吞掉。v1.3.1.13 同时把 raw 写包改成
                // refs 里那颗已验证可用的 writeAndFlush 方法ID（原来现场 GetObjectClass
                // 在 NioSocketChannel 上查不到就静默跳过，日志却照打"已写入"）。
                std::this_thread::sleep_for(std::chrono::milliseconds(400));
                for (int rep = 0; rep < 4 && server.handoff.state() != LoginHandoff::State::Active; ++rep) {
                    WriteLevelChunksLoadStartRaw(env, channel, server.refs.channel.writeAndFlushMid);
                    WritePositionPacketRaw(env, channel, px, py, pz, pyaw, ppitch, -2147483647,
                                           server.refs.channel.writeAndFlushMid);
                    LogText(logtext::LT_MID_LOGIN_22, rep + 1, (int)server.handoff.state());
                    if (rep < 3)
                        std::this_thread::sleep_for(std::chrono::milliseconds(400));
                }
            }
            jclass type = env->GetObjectClass(channel);
            jmethodID flush = env->GetMethodID(type, JniS(kJ_0121), JniS(kJ_0033));
            if (flush)
                env->CallObjectMethod(channel, flush);
            env->DeleteLocalRef(type);
            env->DeleteLocalRef(channel);
        }
        LogText(logtext::LT_MID_LOGIN_16);
        return;
    }
    server.clientState.store(ClientState::Play, std::memory_order_release);
    {
        std::lock_guard<std::mutex> l(server.gateMutex);
        server.clientConnected = true;
    }
    server.gateChanged.notify_all();
    LogText(logtext::LT_LOGIN_14);
}

// 队伍包（原 teams.cpp 迁入，v1.1.6.7 合并）：prepareTeamPacket
namespace {
void check(JNIEnv* env) {
    if (env->ExceptionCheck())
        throw std::runtime_error("team JNI operation failed");
}
std::u16string name(JNIEnv* env, jstring value) {
    if (!value)
        return {};
    const jsize length = env->GetStringLength(value);
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (!chars) {
        // v1.0.7.2: GetStringChars 失败时先清理异常再返回，避免字符串泄漏
        env->ExceptionClear();
        return {};
    }
    std::u16string result(reinterpret_cast<const char16_t*>(chars), length);
    env->ReleaseStringChars(value, chars);
    if (env->ExceptionCheck())
        throw std::runtime_error("team JNI operation failed");
    return result;
}
} // namespace

bool prepareTeamPacket(JNIEnv* env, jobject packet, jobject& output) {
    output = nullptr;
    if (!server.refs.setPlayerTeamPacketCls || !env->IsInstanceOf(packet, server.refs.setPlayerTeamPacketCls)) {
        if (JniClassName(env, packet) == "net.minecraft.network.protocol.game.ClientboundLoginPacket")
            server.teams = TeamState{};
        output = env->NewLocalRef(packet);
        return output != nullptr;
    }
    if (env->PushLocalFrame(32) < 0)
        return false;
    try {
        const auto& refs = server.refs;
        if (!refs.setPlayerTeamCtor || !refs.setPlayerTeamParametersFid || !refs.setPlayerTeamMethodFid ||
            !refs.setPlayerTeamNameFid || !refs.setPlayerTeamPlayersFid)
            throw std::runtime_error("team bindings unavailable");
        jint method = env->GetIntField(packet, refs.setPlayerTeamMethodFid);
        auto team = static_cast<jstring>(env->GetObjectField(packet, refs.setPlayerTeamNameFid));
        jobject players = env->GetObjectField(packet, refs.setPlayerTeamPlayersFid);
        jobject parameters = env->GetObjectField(packet, refs.setPlayerTeamParametersFid);
        check(env);
        jclass collection = env->FindClass("java/util/Collection");
        jmethodID toArray = env->GetMethodID(collection, JniS(kJ_0131), JniS(kJ_0134));
        check(env);
        auto array = static_cast<jobjectArray>(env->CallObjectMethod(players, toArray));
        check(env);
        std::vector<TeamState::Name> names;
        for (jsize i = 0, size = env->GetArrayLength(array); i < size; ++i) {
            auto value = static_cast<jstring>(env->GetObjectArrayElement(array, i));
            names.push_back(name(env, value));
            env->DeleteLocalRef(value);
        }
        auto next = server.teams;
        auto update =
            next.apply(name(env, team), method, names, name(env, server.aPlayer.name), name(env, server.bPlayer.name));
        if (!update.send) {
            server.teams = std::move(next);
            env->PopLocalFrame(nullptr);
            return true;
        }
        jclass listClass = env->FindClass("java/util/ArrayList");
        jmethodID ctor = env->GetMethodID(listClass, JniS(kJ_0007), JniS(kJ_0011));
        jmethodID add = env->GetMethodID(listClass, JniS(kJ_0079), JniS(kJ_0078));
        check(env);
        jobject list = env->NewObject(listClass, ctor);
        check(env);
        for (const auto& player : update.players) {
            jstring value =
                env->NewString(reinterpret_cast<const jchar*>(player.data()), static_cast<jsize>(player.size()));
            check(env);
            env->CallBooleanMethod(list, add, value);
            env->DeleteLocalRef(value);
            check(env);
        }
        jobject result =
            env->NewObject(refs.setPlayerTeamPacketCls, refs.setPlayerTeamCtor, team, method, parameters, list);
        check(env);
        if (!result)
            throw std::runtime_error("team packet unavailable");
        server.teams = std::move(next);
        output = env->PopLocalFrame(result);
        return output != nullptr;
    } catch (const std::exception& error) {
        LogText(logtext::LT_TEAMS_01, error.what());
        LogAndClearException(env, JniS(kJ_0406));
        env->PopLocalFrame(nullptr);
        return false;
    }
}

} // namespace proxy_server

// =========================================================================
//  原 b_server\forwarding.cpp
// =========================================================================
// forwarding.cpp — 双向转发 / bundle 展开 / routeToA



// 合并修正：原 forwarding.cpp 在这里用"全局作用域"再声明一次 ReleaseAInputLock /
// DumpPacketFields，单编译单元下与 proxy_server 内的声明形成两个候选，调用即 ambiguous。
// 定义都在本文件前面的 proxy_server 段，删掉这两行前置声明即可。

namespace proxy_server {

void routeToA(JNIEnv* env, jobject packet) {
    jobject target;
    {
        std::lock_guard<std::mutex> l(server.targetMutex);
        target = server.targetConnection ? env->NewLocalRef(server.targetConnection) : nullptr;
    }
    if (!target)
        return;
    if (!server.refs.connectionSendMid) {
        env->DeleteLocalRef(target);
        return;
    }

    RelayFilter_MarkBypass(env, packet);
    env->CallVoidMethod(target, server.refs.connectionSendMid, packet);
    if (env->ExceptionCheck())
        LogAndClearException(env, JniS(kJ_0413));
    env->DeleteLocalRef(target);
}

// 检查 PlayerInfoUpdate 相关的引用是否都存在（简化超长 if 判断）
static bool hasPlayerInfoUpdateRefs() {
    return server.refs.piu.isReady();
}

// 1.21.8 object-level mirror: build a single-entry ClientboundPlayerInfoUpdatePacket
// for B's own TAB identity (B's profileId), copying latency/gameMode/displayName from
// A's entry, forcing listed=false so B never appears as a second visible entry.
void mirrorPlayerInfoUpdateToB(JNIEnv* env, jobject ch, jobject packet) {
    if (!hasPlayerInfoUpdateRefs())
        return;
    if (!server.aPlayer.ready || !server.bPlayer.ready || !server.bPlayer.uuid || !server.bPlayer.profile)
        return;
    if (!env->IsInstanceOf(packet, server.refs.piu.packetCls))
        return;

    jobject actionsA = env->CallObjectMethod(packet, server.refs.piu.actionsMid);
    if (!actionsA || env->ExceptionCheck()) {
        env->ExceptionClear();
        return;
    }
    jobject entriesA = env->CallObjectMethod(packet, server.refs.piu.entriesMidA);
    if (!entriesA || env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(actionsA);
        return;
    }
    auto contains = [&](jobject action) {
        if (!action)
            return false;
        jboolean r = env->CallBooleanMethod(actionsA, server.refs.piu.collectionContainsMid, action);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        return r == JNI_TRUE;
    };
    const bool hasGameMode = contains(server.refs.piu.actionUpdateGameMode);
    const bool hasListed = contains(server.refs.piu.actionUpdateListed);
    const bool hasLatency = contains(server.refs.piu.actionUpdateLatency);
    const bool hasDisplay = contains(server.refs.piu.actionUpdateDisplayName);
    if (!hasGameMode && !hasListed && !hasLatency && !hasDisplay) {
        env->DeleteLocalRef(entriesA);
        env->DeleteLocalRef(actionsA);
        return;
    }

    // Find A's entry in the original packet.
    jint size = env->CallIntMethod(entriesA, server.refs.piu.listSizeMid);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(entriesA);
        env->DeleteLocalRef(actionsA);
        return;
    }
    jobject aEntry = nullptr;
    for (jint i = 0; i < size && !aEntry; ++i) {
        jobject e = env->CallObjectMethod(entriesA, server.refs.piu.listGetMid, i);
        if (!e || env->ExceptionCheck()) {
            env->ExceptionClear();
            if (e)
                env->DeleteLocalRef(e);
            continue;
        }
        jobject euuid = env->CallObjectMethod(e, server.refs.piu.entryProfileIdMid);
        // v1.1.8.7: 原来 else-if 只清异常，euuid 非空但带异常时局部引用漏了，
        // 解析 A 条目期间每包泄漏一个 ref。
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            if (euuid) {
                env->DeleteLocalRef(euuid);
                euuid = nullptr;
            }
        }
        if (euuid) {
            unsigned char eb[16];
            if (uuidToBytes(env, euuid, eb) && std::memcmp(eb, server.aPlayer.uuidBytes, 16) == 0)
                aEntry = env->NewLocalRef(e);
            env->DeleteLocalRef(euuid);
        }
        env->DeleteLocalRef(e);
    }
    env->DeleteLocalRef(entriesA);
    env->DeleteLocalRef(actionsA);
    if (!aEntry)
        return;

    jint latency = 0;
    jobject gm = nullptr;
    jobject display = nullptr;
    if (hasLatency) {
        latency = env->CallIntMethod(aEntry, server.refs.piu.entryLatencyMid);
        if (env->ExceptionCheck())
            env->ExceptionClear();
    }
    if (hasGameMode) {
        gm = env->CallObjectMethod(aEntry, server.refs.piu.entryGameModeMid);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            gm = nullptr;
        }
    }
    if (hasDisplay) {
        display = env->CallObjectMethod(aEntry, server.refs.piu.entryDisplayNameMid);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            display = nullptr;
        }
    }

    jobject actionsB = env->CallStaticObjectMethod(server.refs.piu.enumSetCls, server.refs.piu.enumSetNoneOfMid,
                                                   server.refs.piu.actionCls);
    if (actionsB && !env->ExceptionCheck()) {
        if (hasGameMode)
            env->CallBooleanMethod(actionsB, server.refs.piu.collectionAddMid, server.refs.piu.actionUpdateGameMode);
        if (hasListed)
            env->CallBooleanMethod(actionsB, server.refs.piu.collectionAddMid, server.refs.piu.actionUpdateListed);
        if (hasLatency)
            env->CallBooleanMethod(actionsB, server.refs.piu.collectionAddMid, server.refs.piu.actionUpdateLatency);
        if (hasDisplay)
            env->CallBooleanMethod(actionsB, server.refs.piu.collectionAddMid, server.refs.piu.actionUpdateDisplayName);
        if (env->ExceptionCheck())
            env->ExceptionClear();
    }

    jobject entriesB = env->NewObject(server.refs.piu.arrayListCls, server.refs.piu.arrayListCtor);
    jobject entry = entriesB ? env->NewObject(server.refs.piu.entryCls, server.refs.piu.entryCtor,
                                              server.bPlayer.uuid, server.bPlayer.profile,
                                              (jboolean)JNI_FALSE, latency, gm ? gm : server.refs.piu.gameTypeSurvival,
                                              display, (jboolean)JNI_FALSE, (jint)0, (jobject)nullptr)
                             : nullptr;
    if (entry && !env->ExceptionCheck())
        env->CallBooleanMethod(entriesB, server.refs.piu.arrayListAddMid, entry);
    if (env->ExceptionCheck())
        env->ExceptionClear();
    if (entry)
        env->DeleteLocalRef(entry);
    if (display)
        env->DeleteLocalRef(display);
    if (gm)
        env->DeleteLocalRef(gm);
    env->DeleteLocalRef(aEntry);

    jobject pkt = (actionsB && entriesB) ? env->NewObject(server.refs.piu.packetCls, server.refs.piu.ctor,
                                                          actionsB, entriesB)
                                         : nullptr;
    if (pkt && !env->ExceptionCheck()) {
        env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, pkt);
        if (env->ExceptionCheck())
            LogAndClearException(env, JniS(kJ_0414));
        LogText(logtext::LT_MIRROR_01,
              hasGameMode, hasListed, hasLatency, hasDisplay);
    } else if (env->ExceptionCheck())
        env->ExceptionClear();
    if (pkt)
        env->DeleteLocalRef(pkt);
    if (entriesB)
        env->DeleteLocalRef(entriesB);
    if (actionsB)
        env->DeleteLocalRef(actionsB);
}

void writeClientPacket(JNIEnv* env, jobject ch, jobject packet) {
    // 透明转发：所有包（含 ClientboundCustomPayloadPacket mod 通道包）原样转发，
    // 过滤/转换由 B 端 Mod（TwinProxyPatch）负责。
    jobject outgoing = nullptr;
    if (!prepareTeamPacket(env, packet, outgoing)) {
        LogAndClearException(env, JniS(kJ_0415));
        env->CallObjectMethod(ch, server.refs.channel.closeMid);
        LogAndClearException(env, JniS(kJ_0416));
        return;
    }
    if (!outgoing) return;
    env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, outgoing);
    env->DeleteLocalRef(outgoing);
    if (env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0417));
        env->CallObjectMethod(ch, server.refs.channel.closeMid);
        LogAndClearException(env, JniS(kJ_0416));
        return;
    }
    mirrorPlayerInfoUpdateToB(env, ch, packet);
}

// FIX-2 (v1.0.9.1): 递归展开加深度上限,恶意/畸形服务端发超深嵌套
// bundle 会直接打爆栈，超过 kMaxBundleDepth 层立即停止展开。
static constexpr int kMaxBundleDepth = 16;
bool forwardBundleExpandedDepth(JNIEnv* env, jobject ch, jobject packet, int depth);  // FIX-2: depth 版前置声明

bool forwardBundleExpanded(JNIEnv* env, jobject ch, jobject packet) {
    return forwardBundleExpandedDepth(env, ch, packet, 0);
}

bool forwardBundleExpandedDepth(JNIEnv* env, jobject ch, jobject packet, int depth) {
    if (depth >= kMaxBundleDepth) {
        LogText(logtext::LT_BUNDLE_01, kMaxBundleDepth);
        return true;
    }
    if (!server.refs.bundlePacketCls || !server.refs.bundleSubPacketsMid || !server.refs.iterableIteratorMid ||
        !server.refs.iteratorHasNextMid || !server.refs.iteratorNextMid)
        return false;
    if (!env->IsInstanceOf(packet, server.refs.bundlePacketCls))
        return false;

    jobject iterable = env->CallObjectMethod(packet, server.refs.bundleSubPacketsMid);
    if (env->ExceptionCheck() || !iterable) {
        LogAndClearException(env, JniS(kJ_0418));
        return true;
    }
    jobject it = env->CallObjectMethod(iterable, server.refs.iterableIteratorMid);
    env->DeleteLocalRef(iterable);
    if (env->ExceptionCheck() || !it) {
        LogAndClearException(env, JniS(kJ_0419));
        return true;
    }

    int forwarded = 0, nulls = 0;
    while (true) {
        jboolean more = env->CallBooleanMethod(it, server.refs.iteratorHasNextMid);
        if (env->ExceptionCheck()) {
            LogAndClearException(env, JniS(kJ_0420));
            break;
        }
        if (!more)
            break;

        jobject sub = env->CallObjectMethod(it, server.refs.iteratorNextMid);
        if (env->ExceptionCheck()) {
            LogAndClearException(env, JniS(kJ_0421));
            break;
        }
        if (!sub) {
            ++nulls;
            continue;
        }

        if (!forwardBundleExpandedDepth(env, ch, sub, depth + 1)) {
            writeClientPacket(env, ch, sub);
        }
        env->DeleteLocalRef(sub);
        ++forwarded;
    }
    env->DeleteLocalRef(it);
    if (nulls > 0)
        LogText(logtext::LT_BUNDLE_02, forwarded, nulls);
    return true;
}

void handleClientPacket(JNIEnv* env, jobject ctx, jobject msg) {
    jobject ch = env->CallObjectMethod(ctx, server.refs.contextChannelMid);
    if (env->ExceptionCheck()) {
        // v1.1.6.3: 只 return 会把 pending exception 带出 native 边界，抛给解码链上的调用方；
        // 这里必须先清掉异常状态。
        LogAndClearException(env, JniS(kJ_0422));
        return;
    }
    if (!ch)
        return;
    std::string cls = JniClassName(env, msg);
    ClientState state = server.clientState.load(std::memory_order_acquire);
    if (state == ClientState::AwaitHandshake || state == ClientState::AwaitLogin ||
        state == ClientState::Configuring)
        LogText(logtext::LT_BSERVER_03, cls.c_str(), (int)state);

    if (server.refs.intentPacketCls && env->IsInstanceOf(msg, server.refs.intentPacketCls)) {
        bool isStatus = false;
        if (server.refs.intentionPacketIntentFid) {
            jobject intent = env->GetObjectField(msg, server.refs.intentionPacketIntentFid);
            if (intent) {
                if (server.refs.clientIntentStatus && env->IsSameObject(intent, server.refs.clientIntentStatus))
                    isStatus = true;
                env->DeleteLocalRef(intent);
            }
        }
        if (isStatus) {
            if (server.refs.statusServerboundFid && server.refs.statusClientboundFid) {
                jobject sb = env->GetStaticObjectField(server.refs.statusProtocolsCls, server.refs.statusServerboundFid);
                jobject cb = env->GetStaticObjectField(server.refs.statusProtocolsCls, server.refs.statusClientboundFid);
                if (sb && cb && !env->ExceptionCheck())
                    switchBProtocol(env, ch, sb, cb);
                if (env->ExceptionCheck())
                    env->ExceptionClear();
                if (sb)
                    env->DeleteLocalRef(sb);
                if (cb)
                    env->DeleteLocalRef(cb);
            }
            LogText(logtext::LT_BSERVER_04);
        } else {
            if (server.refs.loginServerboundFid && server.refs.loginClientboundFid) {
                jobject sb = env->GetStaticObjectField(server.refs.loginProtocolsCls, server.refs.loginServerboundFid);
                jobject cb = env->GetStaticObjectField(server.refs.loginProtocolsCls, server.refs.loginClientboundFid);
                if (sb && cb && !env->ExceptionCheck())
                    switchBProtocol(env, ch, sb, cb);
                if (env->ExceptionCheck())
                    env->ExceptionClear();
                if (sb)
                    env->DeleteLocalRef(sb);
                if (cb)
                    env->DeleteLocalRef(cb);
            }
            bool occupied = false;
            jobject stale = nullptr;
            {
                std::lock_guard<std::mutex> l(server.clientMutex);
                // v1.3.1.17: 旧连接不立刻关就会一直占着 clientChannel，继续吃 A 的
                // 数据，后面 raw 写包全打进死通道（future 挂起，B 一个字节收不到）。
                // 这里把旧对象摘下来接管，锁外立刻 close 再释放引用。
                if (server.clientChannel && !env->IsSameObject(ch, server.clientChannel)) {
                    stale = server.clientChannel;
                    server.clientChannel = nullptr;
                }
                if (!server.clientChannel) {
                    server.clientChannel = env->NewGlobalRef(ch);
                    if (!server.clientChannel) {
                        if (stale)
                            env->DeleteGlobalRef(stale);
                        return;
                    }
                    server.clientState.store(ClientState::AwaitLogin, std::memory_order_release);
                } else {
                    occupied = true;
                }
            }
            if (stale) {
                LogText(logtext::LT_MID_LOGIN_25, (void*)stale, (void*)ch);
                if (server.refs.channel.closeMid) {
                    jobject fut = env->CallObjectMethod(stale, server.refs.channel.closeMid);
                    if (env->ExceptionCheck())
                        env->ExceptionClear();
                    if (fut)
                        env->DeleteLocalRef(fut);
                }
                env->DeleteGlobalRef(stale);
                stale = nullptr;
            }
            if (occupied) {
                env->CallObjectMethod(ch, server.refs.channel.closeMid);
                return;
            }
            LogText(logtext::LT_BSERVER_05);
        }
        return;
    }

    if (server.refs.statusRequestPacketCls && env->IsInstanceOf(msg, server.refs.statusRequestPacketCls)) {
        jobject response = server.refs.statusClassLoader
                               ? BuildStatusResponse(env, server.refs.statusClassLoader, currentServerMotd(env))
                               : nullptr;
        if (!response && server.refs.statusResponse)
            response = env->NewLocalRef(server.refs.statusResponse);
        if (!response) {
            LogText(logtext::LT_STATUS_02);
            env->CallObjectMethod(ch, server.refs.channel.closeMid);
            return;
        }
        env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, response);
        if (env->ExceptionCheck())
            LogAndClearException(env, JniS(kJ_0423));
        else
            LogText(logtext::LT_STATUS_03, kLanMotd);
        return;
    }

    if (server.refs.pingRequestPacketCls && env->IsInstanceOf(msg, server.refs.pingRequestPacketCls)) {
        jlong t = 0;
        if (server.refs.pingRequestPacketTimeFid)
            t = env->GetLongField(msg, server.refs.pingRequestPacketTimeFid);
        if (server.refs.pongResponsePacketCtor) {
            jobject pong = env->NewObject(server.refs.pongResponsePacketCls, server.refs.pongResponsePacketCtor, t);
            if (pong && !env->ExceptionCheck())
                env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, pong);
            LogText(logtext::LT_BSERVER_06, (long long)t);
        }
        return;
    }

    {
        std::lock_guard<std::mutex> l(server.clientMutex);
        if (!server.clientChannel || !env->IsSameObject(ch, server.clientChannel))
            return;
    }
    if (state == ClientState::AwaitLogin && server.refs.helloPacketCls &&
        env->IsInstanceOf(msg, server.refs.helloPacketCls)) {
        completeLogin(env, msg);
        return;
    }

    // 1.21.8: login acknowledgement moves the B channel into CONFIGURATION.
    if (state == ClientState::AwaitLogin && cls == "net.minecraft.network.protocol.login.ServerboundLoginAcknowledgedPacket") {
        if (!server.refs.configProtocolsCls || !server.refs.configServerboundFid ||
            !server.refs.configClientboundFid || !server.refs.finishConfigInstance) {
            LogText(logtext::LT_LOGIN_01);
            env->CallObjectMethod(ch, server.refs.channel.closeMid);
            if (env->ExceptionCheck())
                env->ExceptionClear();
            return;
        }
        jobject sb = env->GetStaticObjectField(server.refs.configProtocolsCls, server.refs.configServerboundFid);
        jobject cb = env->GetStaticObjectField(server.refs.configProtocolsCls, server.refs.configClientboundFid);
        if (sb && cb && !env->ExceptionCheck())
            switchBProtocol(env, ch, sb, cb);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        if (sb)
            env->DeleteLocalRef(sb);
        if (cb)
            env->DeleteLocalRef(cb);
        // 1.21.8 / ViaFabricPlus: the server leads CONFIGURATION with its
        if (server.refs.selectKnownPacksCls && server.refs.selectKnownPacksCtor && server.refs.collectionsCls &&
            server.refs.emptyListMid) {
            jobject empty = env->CallStaticObjectMethod(server.refs.collectionsCls, server.refs.emptyListMid);
            jobject skp = env->NewObject(server.refs.selectKnownPacksCls, server.refs.selectKnownPacksCtor, empty);
            if (skp && !env->ExceptionCheck()) {
                env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, skp);
                if (env->ExceptionCheck())
                    LogAndClearException(env, JniS(kJ_0424));
            } else if (env->ExceptionCheck()) {
                LogAndClearException(env, JniS(kJ_0425));
            }
            if (skp)
                env->DeleteLocalRef(skp);
            if (empty)
                env->DeleteLocalRef(empty);
        } else {
            LogText(logtext::LT_LOGIN_02);
        }
        server.clientState.store(ClientState::Configuring, std::memory_order_release);
        LogText(logtext::LT_BSERVER_07);
        return;
    }

    // 1.21.8: B replied to our (empty) known-packs list. Modern clients are
    if (state == ClientState::Configuring &&
        cls == "net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks") {
        int rdCount = -1;
        {
            std::lock_guard<std::recursive_mutex> dispatch(server.dispatchMutex);
            rdCount = StreamRegistryDataToB(env, ch);
            if (rdCount >= 0 && !server.bFinishSent && server.refs.finishConfigInstance) {
                jobject finish = env->NewLocalRef(server.refs.finishConfigInstance);
                if (finish) {
                    env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, finish);
                    if (env->ExceptionCheck())
                        LogAndClearException(env, JniS(kJ_0426));
                    env->DeleteLocalRef(finish);
                    server.bFinishSent = true;
                }
            }
        }
        LogText(logtext::LT_BSERVER_08, rdCount);
        return;
    }

    // 1.21.8: the client is done with CONFIGURATION once we see this packet.
    if (state == ClientState::Configuring &&
        cls == "net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket") {
        finishBLogin(env, ch);
        return;
    }

    std::lock_guard<std::recursive_mutex> dispatch(server.dispatchMutex);
    if (cls == "net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket" &&
        server.refs.teleportAckId) {
        jint id = env->CallIntMethod(msg, server.refs.teleportAckId);
        if (env->ExceptionCheck()) {
            // v1.1.6.3: 同上，清异常再返回，避免污染整条 PLAY 解码链
            LogAndClearException(env, JniS(kJ_0427));
            return;
        }
        if (server.handoff.acknowledge(id)) {
            if (server.clientState.load() == ClientState::AwaitReady &&
                server.handoff.state() == LoginHandoff::State::Active) {
                server.clientState.store(ClientState::Play, std::memory_order_release);
                LogText(logtext::LT_MID_LOGIN_01);
                // 1.3.6.9: B 已经真正进了世界，把 A 那批常驻实体补发给它。
                BServer_ReplayAddEntities(env, ch);
            }
            return;
        }
    }

    if (server.clientState.load(std::memory_order_acquire) == ClientState::Play) {
        if (packet_policy::allowFromB(cls)) {
            routeToA(env, msg);
        } else {
            // v1.1.6.3: 被策略挡下的 B→A 包要留可查记录,模块层移除后，这里是唯一能解释
            // "某个包为什么没到 A" 的地方。前 10 条全记，之后每 200 条打一次，避免刷爆日志。
            // 计数器在 dispatchMutex 保护下递增，不需要额外加锁。
            static unsigned s_dropB = 0;
            unsigned n = ++s_dropB;
            if (n <= 10 || (n % 200) == 0)
                LogText(logtext::LT_PLAY_01, cls.c_str(), n);
        }
    }
}

} // namespace proxy_server

using namespace proxy_server;

// ---- 1.3.6.9: A 端 add_entity 缓存 + B 进世界补发 ----
// A 已经站在世界里的实体，S 不会再发 add_entity；B 后加入就只能看到一个空世界。
// 这里把 A 收到的 add_entity 原包留一份（按实体 id 覆盖），B 一进世界就照着重放，
// 走的是和实时转发完全相同的写包路径，A→B 的字段修正照旧由 B 端 Patch 处理。
namespace {
struct AddEntityCache {
    static constexpr size_t kMax = 4000;
    std::mutex mu;
    std::unordered_map<jint, jobject> byId;   // entityId -> GlobalRef(packet)
    std::deque<jint> order;                   // 淘汰顺序
};
AddEntityCache g_addEnt;
std::atomic<unsigned> g_entCacheHits{0};

void CacheAddEntityFromA(JNIEnv* env, jobject packet) {
    if (!server.refs.addEntityIdMid) return;
    jint id = env->CallIntMethod(packet, server.refs.addEntityIdMid);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return;
    }
    jobject ref = env->NewGlobalRef(packet);
    if (!ref) return;
    unsigned total = 0;
    {
        std::lock_guard<std::mutex> l(g_addEnt.mu);
        auto it = g_addEnt.byId.find(id);
        if (it != g_addEnt.byId.end()) {
            env->DeleteGlobalRef(it->second);
            it->second = ref;
        } else {
            g_addEnt.byId.emplace(id, ref);
            g_addEnt.order.push_back(id);
            while (g_addEnt.order.size() > AddEntityCache::kMax) {
                jint old = g_addEnt.order.front();
                g_addEnt.order.pop_front();
                auto o = g_addEnt.byId.find(old);
                if (o != g_addEnt.byId.end()) {
                    env->DeleteGlobalRef(o->second);
                    g_addEnt.byId.erase(o);
                }
            }
        }
        total = static_cast<unsigned>(g_addEnt.byId.size());
    }
    unsigned n = g_entCacheHits.fetch_add(1) + 1;
    if (n <= 5 || (n % 500) == 0)
        LogText(logtext::LT_ENTCACHE_01, (int)id, (int)total);
}
}

void BServer_ReplayAddEntities(JNIEnv* env, jobject ch) {
    if (!ch) return;
    std::vector<jobject> batch;
    {
        std::lock_guard<std::mutex> l(g_addEnt.mu);
        batch.reserve(g_addEnt.byId.size());
        for (auto& kv : g_addEnt.byId) {
            jobject p = env->NewLocalRef(kv.second);
            if (p) batch.push_back(p);
        }
    }
    if (batch.empty()) return;
    int sent = 0;
    for (jobject p : batch) {
        writeClientPacket(env, ch, p);
        env->DeleteLocalRef(p);
        ++sent;
    }
    LogText(logtext::LT_ENTCACHE_02, sent);
}

static void BServer_ForwardToBInner(JNIEnv* env, jobject packet);
void DumpPacketFields(JNIEnv* env, jobject packet, const char* tag);

// Re-apply the A input lock as soon as B traffic starts flowing: by then A is
// in-game and its window title has settled to "Minecraft 1.21.8 ...", so the
// Win32 lock reliably finds the window (the injection-time apply may have run
// while A was still on the "Minecraft NeoForge Loading ..." screen).
namespace proxy_server { void ApplyAInputLock(); int ControlClaimState(); }

void DumpPacketFields(JNIEnv* env, jobject packet, const char* tag) {
    if (!packet) return;
    jclass objCls   = env->FindClass("java/lang/Object");
    jclass classCls = env->FindClass("java/lang/Class");
    jclass fieldCls = env->FindClass("java/lang/reflect/Field");
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        if (objCls) env->DeleteLocalRef(objCls);
        if (classCls) env->DeleteLocalRef(classCls);
        if (fieldCls) env->DeleteLocalRef(fieldCls);
        return;
    }
    jmethodID getDeclaredFields = env->GetMethodID(classCls, JniS(kJ_0122), JniS(kJ_0123));
    jmethodID fGetName      = env->GetMethodID(fieldCls, JniS(kJ_0054), JniS(kJ_0055));
    jmethodID fGetType      = env->GetMethodID(fieldCls, JniS(kJ_0144), JniS(kJ_0145));
    jmethodID fSetAccessible= env->GetMethodID(fieldCls, JniS(kJ_0124), JniS(kJ_0125));
    jmethodID fGet          = env->GetMethodID(fieldCls, JniS(kJ_0047), JniS(kJ_0102));
    jmethodID cGetSimpleName= env->GetMethodID(classCls, JniS(kJ_0146), JniS(kJ_0055));
    jmethodID oToString     = env->GetMethodID(objCls, JniS(kJ_0127), JniS(kJ_0055));

    jclass selfCls = env->GetObjectClass(packet);
    jobjectArray fields = (jobjectArray)env->CallObjectMethod(selfCls, getDeclaredFields);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(selfCls);
        if (fields) env->DeleteLocalRef(fields);
        env->DeleteLocalRef(objCls);
        env->DeleteLocalRef(classCls);
        env->DeleteLocalRef(fieldCls);
        return;
    }
    jsize n = env->GetArrayLength(fields);
    LogText(logtext::LT_DUMP_11, tag, (int)n);
    for (jsize i = 0; i < n; ++i) {
        jobject f = env->GetObjectArrayElement(fields, i);
        env->CallVoidMethod(f, fSetAccessible, JNI_TRUE);
        if (env->ExceptionCheck()) env->ExceptionClear();
        jstring nm = (jstring)env->CallObjectMethod(f, fGetName);
        jclass  ty = (jclass)env->CallObjectMethod(f, fGetType);
        jstring tn = (jstring)env->CallObjectMethod(ty, cGetSimpleName);
        jobject val = env->CallObjectMethod(f, fGet, packet);
        if (env->ExceptionCheck()) { env->ExceptionClear(); val = nullptr; }
        const char* ncs = nm ? env->GetStringUTFChars(nm, nullptr) : nullptr;
        const char* tcs = tn ? env->GetStringUTFChars(tn, nullptr) : nullptr;
        std::string vs = "null";
        if (val) {
            jstring vals = (jstring)env->CallObjectMethod(val, oToString);
            if (vals) {
                const char* vv = env->GetStringUTFChars(vals, nullptr);
                if (vv) { vs = vv; env->ReleaseStringUTFChars(vals, vv); }
                env->DeleteLocalRef(vals);
            }
        }
        LogText(logtext::LT_DUMP_12, tag, tcs ? tcs : "?", ncs ? ncs : "?", vs.substr(0, 90).c_str());
        if (ncs) env->ReleaseStringUTFChars(nm, ncs);
        if (tcs) env->ReleaseStringUTFChars(tn, tcs);
        if (nm) env->DeleteLocalRef(nm);
        if (ty) env->DeleteLocalRef(ty);
        if (tn) env->DeleteLocalRef(tn);
        if (val) env->DeleteLocalRef(val);
        env->DeleteLocalRef(f);
    }
    env->DeleteLocalRef(fields);
    env->DeleteLocalRef(selfCls);
    env->DeleteLocalRef(objCls);
    env->DeleteLocalRef(classCls);
    env->DeleteLocalRef(fieldCls);
}

void BServer_ForwardToB(JNIEnv* env, jobject packet) {
    if (!packet)
        return;

    // v1.1.8.8: 只有 B 真正还连着才锁 A 输入。
    bool bSessionAlive = false;
    {
        std::lock_guard<std::mutex> l(server.clientMutex);
        bSessionAlive = server.clientChannel != nullptr;
    }
    if (ControlClaimState() != 3 && bSessionAlive) {
        ApplyAInputLock();
    } else if (!bSessionAlive && ControlClaimState() == 2) {
        // 兜底：会话已结束但仲裁态还停在 B_CONTROL（例如 channelInactive 没走到），
        // 这里释放，保证 A 的输入锁不会残留。
        ReleaseAInputLock();
    }

    // Never let a C++ exception escape into the JVM's native-call boundary;
    // that terminates A. Any per-packet failure is logged and skipped.
    try {
        BServer_ForwardToBInner(env, packet);
    } catch (const std::exception& e) {
        LogText(logtext::LT_FORWARD_01, e.what());
        LogAndClearException(env, JniS(kJ_0428));
    } catch (...) {
        LogText(logtext::LT_FORWARD_02);
        LogAndClearException(env, JniS(kJ_0428));
    }
}

static void BServer_ForwardToBInner(JNIEnv* env, jobject packet) {

    // CONFIGURATION phase: cache A's tag data (ClientboundUpdateTagsPacket).
    // It is forwarded to B right after the registry stream in
    // StreamRegistryDataToB, because B decodes registry entries that reference
    // tags (e.g. enchantment entries referencing #minecraft:enchantable/mace);
    // without tags B disconnects with "Missing tag ... in 'minecraft:item'".
    if (server.refs.updateTagsPacketCls && env->IsInstanceOf(packet, server.refs.updateTagsPacketCls)) {
        if (server.cachedTagsPacket) {
            env->DeleteGlobalRef(server.cachedTagsPacket);
            server.cachedTagsPacket = nullptr;
        }
        server.cachedTagsPacket = env->NewGlobalRef(packet);
        LogText(logtext::LT_A_01);
        return;
    }

    // 1.3.6.9: 不管当前是哪个阶段，先把 A 侧实体生成包留档，B 进世界后补发。
    if (server.refs.addEntityPacketCls && env->IsInstanceOf(packet, server.refs.addEntityPacketCls))
        CacheAddEntityFromA(env, packet);

    std::lock_guard<std::recursive_mutex> dispatch(server.dispatchMutex);
    ClientState state = server.clientState.load(std::memory_order_acquire);
    if (server.stopping.load() ||
        (state != ClientState::Play && state != ClientState::Syncing && state != ClientState::AwaitReady))
        return;

    std::string cls = JniClassName(env, packet);
    // v1.1.6.7: 规则判定与动作执行已整体迁入 policy_rules.cpp（与规则引擎同一文件）。
    // true = 继续转发（包可能已被换成空实现包）；false = 本包已消费，直接返回。
    if (!policy_rules::ApplyToPacket(env, packet, cls,
                                     server.refs.noopBridgeCls, server.refs.noopBridgeMakeMid))
        return;
    // 每包日志会洪泛写盘（Netty 线程同步 WriteFile），导致 A 端卡顿/keepalive 超时。
    // 改为低频采样汇总：每 2048 包记一条，Web 面板按 FWD 标记统计。
    static std::atomic<long long> s_fwdCounter{0};
    long long n = s_fwdCounter.fetch_add(1, std::memory_order_relaxed) + 1;
    if ((n & 2047) == 0)
        LogText(logtext::LT_FWD_01, n);
    if (!packet_policy::isSessionPacket(cls, server.bPlayReady))
        return;
    if (state == ClientState::Syncing) {
        // 登录中段不再囤 A 的实流包：A 进游戏后每秒上千个高频包，全塞
        // pendingPackets 会让 finishBLogin 的 flush 跑过 20s 看门狗，
        // 末尾 position 永远发不出去，B 也就不回 accept，30s 踢一轮。
        static unsigned s_syncDrop = 0;
        unsigned n = ++s_syncDrop;
        if (n <= 5 || (n % 5000) == 0)
            LogText(logtext::LT_MID_LOGIN_20, cls.c_str(), n);
        return;
    }

    jobject ch;
    {
        std::lock_guard<std::mutex> l(server.clientMutex);
        ch = server.clientChannel ? env->NewLocalRef(server.clientChannel) : nullptr;
    }
    if (!ch)
        return;

    // Deferred PLAY codec switch (B-first mode): A has just reached PLAY, so its
    // first forwarded packet is safe to adopt. Push B's own TAB entry first.
    if (server.bPlayPending) {
        if (ensureBPlayProtocols(env)) {
            // v1.0.1.9: ensureBPlayProtocols 提取的方向与变量名相反,
            switchBProtocol(env, ch, server.refs.playClientboundProto, server.refs.playServerboundProto);
            server.bPlayReady = true;
            LogText(logtext::LT_BSERVER_09);
            sendSelfInfoToB(env, server.bPlayer.uuid, server.bPlayer.name);
        } else {
            env->DeleteLocalRef(ch);
            return;
        }
    }

    // 定位: 转发耗时检测,Netty 线程上单个包处理超过 50ms 视为卡顿，
    // 可能导致 A 端 keep_alive 响应超时被服务器踢（"随机连接中断"）
    LARGE_INTEGER f_t0, f_t1, f_freq;
    QueryPerformanceFrequency(&f_freq);
    QueryPerformanceCounter(&f_t0);

    if (!forwardBundleExpanded(env, ch, packet)) {
        writeClientPacket(env, ch, packet);
    }

    QueryPerformanceCounter(&f_t1);
    double f_ms = (f_t1.QuadPart - f_t0.QuadPart) * 1000.0 / static_cast<double>(f_freq.QuadPart);
    if (f_ms > 50.0)
        LogText(logtext::LT_SLOW_01, f_ms, cls.substr(0, 100).c_str());

    env->DeleteLocalRef(ch);
}

// =========================================================================
//  原 b_server\registry_data.cpp
// =========================================================================
// registry_data.cpp — 注册表与 tags 流式下发




namespace proxy_server {

namespace {

std::mutex g_rdMutex;
std::vector<jobject> g_rdPackets;   // owned global refs collected during packRegistries
// v1.2.8.9: 由 Netty 线程（Native_collect）写、主线程（StreamRegistryDataToB）读，
// 原来是无锁普通 bool，属数据竞争。改原子。
std::atomic<bool> g_rdCollecting{false};

jclass g_collectorCls = nullptr;    // global ref to the generated BiConsumer class
jmethodID g_collectorCtor = nullptr;

jmethodID g_rdRegM = nullptr;       // ClientboundRegistryDataPacket.registry()
jmethodID g_rkToStrM = nullptr;     // ResourceKey.toString()
jmethodID g_rkRegM = nullptr;       // ResourceKey.registry() -> ResourceLocation
jmethodID g_rlNsM = nullptr;        // ResourceLocation.getNamespace() -> String

void LogRegistryKey(JNIEnv* env, jobject packet, const char* prefix) {
    if (!g_rdRegM || !g_rkToStrM)
        return;
    jobject rk = env->CallObjectMethod(packet, g_rdRegM);
    if (!rk || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0429));
        return;
    }
    jstring js = (jstring)env->CallObjectMethod(rk, g_rkToStrM);
    if (js) {
        const char* s = env->GetStringUTFChars(js, nullptr);
        LogText(logtext::LT_REGISTRY_01, prefix, s ? s : "?");
        if (s)
            env->ReleaseStringUTFChars(js, s);
        env->DeleteLocalRef(js);
    }
    env->DeleteLocalRef(rk);
}

// Only forward registries from the vanilla "minecraft" namespace. A's
bool RegistryKeyIsVanilla(JNIEnv* env, jobject packet) {
    if (!g_rdRegM || !g_rkRegM || !g_rlNsM)
        return true;
    jobject rk = env->CallObjectMethod(packet, g_rdRegM);
    if (!rk || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0430));
        return true;
    }
    jobject rl = env->CallObjectMethod(rk, g_rkRegM);
    if (!rl || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0431));
        if (rk) env->DeleteLocalRef(rk);
        return true;
    }
    jstring ns = (jstring)env->CallObjectMethod(rl, g_rlNsM);
    bool vanilla = false;
    if (ns) {
        const char* nsC = env->GetStringUTFChars(ns, nullptr);
        vanilla = nsC && strcmp(nsC, "minecraft") == 0;
        LogText(logtext::LT_REGISTRY_02, nsC ? nsC : "?", vanilla ? "keep" : "skip");
        if (nsC)
            env->ReleaseStringUTFChars(ns, nsC);
        env->DeleteLocalRef(ns);
    }
    env->DeleteLocalRef(rl);
    env->DeleteLocalRef(rk);
    LogAndClearException(env, JniS(kJ_0432));
    return vanilla;
}

void JNICALL Native_collect(JNIEnv* env, jclass, jobject packet) {
    try {
        if (!g_rdCollecting.load(std::memory_order_acquire))
            return;
        if (!RegistryKeyIsVanilla(env, packet))
            return;
        LogRegistryKey(env, packet, "collect");
        jobject gref = env->NewGlobalRef(packet);
        if (gref) {
            std::lock_guard<std::mutex> lock(g_rdMutex);
            g_rdPackets.push_back(gref);
        }
    } catch (...) {
        LogText(logtext::LT_REGISTRY_03);
        LogAndClearException(env, JniS(kJ_0433));
    }
}

bool EnsureCollectorClass(JNIEnv* env, jobject mcLoader) {
    if (g_collectorCls && g_collectorCtor)
        return true;
    std::string name = MakeInternalName(GetTrampolinePackage(), GenerateRandomClassName(2, 3));
    ClassBuilder cb(name, "java/lang/Object", 52);
    cb.setInterfaces({"java/util/function/BiConsumer"});
    u2 objectCtor = cb.methodRef(JniS(kJ_0126), JniS(kJ_0007), JniS(kJ_0011));
    cb.addCodedMethod(JniS(kJ_0007), JniS(kJ_0011), ACC_PUBLIC, {0x2A, 0xB7, u1(objectCtor >> 8), u1(objectCtor), 0xB1}, 1, 1);
    u2 rdpCls = cb.classRef("net/minecraft/network/protocol/configuration/ClientboundRegistryDataPacket");
    u2 rkCls = cb.classRef("net/minecraft/resources/ResourceKey");
    u2 listCls = cb.classRef("java/util/List");
    u2 rdpCtor = cb.methodRef(JniS(kJ_0147),
                              JniS(kJ_0007), JniS(kJ_0019));
    u2 collect = cb.methodRef(name, JniS(kJ_0148),
                              JniS(kJ_0149));
    // public void accept(Object key, Object entries) {
    //     collect(new ClientboundRegistryDataPacket((ResourceKey) key, (List) entries));
    // }
    std::vector<u1> code = {
        0xBB, u1(rdpCls >> 8), u1(rdpCls),   // new ClientboundRegistryDataPacket
        0x59,                                // dup
        0x2B,                                // aload_1 (key)
        0xC0, u1(rkCls >> 8), u1(rkCls),      // checkcast ResourceKey
        0x2C,                                // aload_2 (entries)
        0xC0, u1(listCls >> 8), u1(listCls), // checkcast List
        0xB7, u1(rdpCtor >> 8), u1(rdpCtor), // invokespecial <init>
        0xB8, u1(collect >> 8), u1(collect), // invokestatic collect(packet)
        0xB1                                 // return
    };
    cb.addCodedMethod(JniS(kJ_0150), JniS(kJ_0151), ACC_PUBLIC, code, 4, 3);
    cb.addNativeMethod(JniS(kJ_0148),
                       JniS(kJ_0149),
                       ACC_PUBLIC | ACC_STATIC | ACC_NATIVE);
    auto bytes = cb.build();
    jclass cls = env->DefineClass(name.c_str(), mcLoader,
                                  reinterpret_cast<const jbyte*>(bytes.data()), (jsize)bytes.size());
    if (!cls) {
        LogAndClearException(env, JniS(kJ_0434));
        return false;
    }
    JNINativeMethod binding{const_cast<char*>(JniS(kJ_0148)),
                            const_cast<char*>(JniS(kJ_0149)),
                            reinterpret_cast<void*>(&Native_collect)};
    bool ok = env->RegisterNatives(cls, &binding, 1) == JNI_OK;
    if (ok)
        g_collectorCtor = env->GetMethodID(cls, JniS(kJ_0007), JniS(kJ_0011));
    if (ok && g_collectorCtor)
        g_collectorCls = static_cast<jclass>(env->NewGlobalRef(cls));
    env->DeleteLocalRef(cls);
    LogAndClearException(env, JniS(kJ_0435));

    jclass rdpJCls = LoadClassInLoader(env, mcLoader,
        "net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket");
    jclass rkJCls = LoadClassInLoader(env, mcLoader, "net.minecraft.resources.ResourceKey");
    jclass rlCls = LoadClassInLoader(env, mcLoader, "net.minecraft.resources.ResourceLocation");
    if (rdpJCls && rkJCls) {
        g_rdRegM = env->GetMethodID(rdpJCls, JniS(kJ_0152), JniS(kJ_0153));
        g_rkToStrM = env->GetMethodID(rkJCls, JniS(kJ_0127), JniS(kJ_0055));
        g_rkRegM = env->GetMethodID(rkJCls, JniS(kJ_0152), JniS(kJ_0154));
    }
    if (rlCls)
        g_rlNsM = env->GetMethodID(rlCls, JniS(kJ_0155), JniS(kJ_0055));
    if (rdpJCls) env->DeleteLocalRef(rdpJCls);
    if (rkJCls) env->DeleteLocalRef(rkJCls);
    if (rlCls) env->DeleteLocalRef(rlCls);
    LogAndClearException(env, JniS(kJ_0436));
    return g_collectorCls && g_collectorCtor;
}

void ClearPackets(JNIEnv* env) {
    std::lock_guard<std::mutex> lock(g_rdMutex);
    for (jobject p : g_rdPackets)
        env->DeleteGlobalRef(p);
    g_rdPackets.clear();
    g_rdCollecting.store(false, std::memory_order_release);
}

// Build A's tag data (ClientboundUpdateTagsPacket) from A's live RegistryAccess
bool SendATagsToB(JNIEnv* env, jobject ch, jobject mcLoader, jobject frozen) {
    if (!frozen || !ch || !server.refs.channel.writeAndFlushMid || !mcLoader)
        return false;

    jclass raCls = env->GetObjectClass(frozen);
    jmethodID registriesMid = raCls ? env->GetMethodID(raCls, JniS(kJ_0156), JniS(kJ_0157)) : nullptr;
    if (!registriesMid) {
        LogAndClearException(env, JniS(kJ_0437));
        if (raCls) env->DeleteLocalRef(raCls);
        return false;
    }
    jobject stream = env->CallObjectMethod(frozen, registriesMid);
    if (!stream || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0438));
        if (raCls) env->DeleteLocalRef(raCls);
        return false;
    }
    jclass streamCls = env->GetObjectClass(stream);
    jmethodID toListMid = streamCls ? env->GetMethodID(streamCls, JniS(kJ_0158), JniS(kJ_0018)) : nullptr;
    if (!toListMid) {
        LogAndClearException(env, JniS(kJ_0439));
        env->DeleteLocalRef(stream);
        if (streamCls) env->DeleteLocalRef(streamCls);
        if (raCls) env->DeleteLocalRef(raCls);
        return false;
    }
    jobject list = env->CallObjectMethod(stream, toListMid);
    env->DeleteLocalRef(stream);
    if (streamCls) env->DeleteLocalRef(streamCls);
    if (raCls) env->DeleteLocalRef(raCls);
    if (!list || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0440));
        return false;
    }

    jclass entryCls = LoadClassInLoader(env, mcLoader, "net.minecraft.core.RegistryAccess$RegistryEntry");
    jmethodID keyMid = entryCls ? env->GetMethodID(entryCls, JniS(kJ_0159), JniS(kJ_0153)) : nullptr;
    jmethodID valueMid = entryCls ? env->GetMethodID(entryCls, JniS(kJ_0160), JniS(kJ_0161)) : nullptr;
    jclass tnsCls = LoadClassInLoader(env, mcLoader, "net.minecraft.tags.TagNetworkSerialization");
    jmethodID serializeMid = tnsCls ? env->GetStaticMethodID(tnsCls, JniS(kJ_0162),
        JniS(kJ_0163)) : nullptr;
    jclass mapCls = env->FindClass("java/util/HashMap");
    jmethodID mapCtor = mapCls ? env->GetMethodID(mapCls, JniS(kJ_0007), JniS(kJ_0011)) : nullptr;
    jmethodID mapPutMid = mapCls ? env->GetMethodID(mapCls, JniS(kJ_0164), JniS(kJ_0165)) : nullptr;
    jclass utCls = LoadClassInLoader(env, mcLoader, "net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket");
    jmethodID utCtor = utCls ? env->GetMethodID(utCls, JniS(kJ_0007), JniS(kJ_0166)) : nullptr;

    bool sent = false;
    jobject map = nullptr;
    if (entryCls && keyMid && valueMid && tnsCls && serializeMid && mapCls && mapCtor && mapPutMid && utCls && utCtor) {
        map = env->NewObject(mapCls, mapCtor);
        if (map && !env->ExceptionCheck()) {
            jclass listCls = env->GetObjectClass(list);
            jmethodID sizeMid = listCls ? env->GetMethodID(listCls, JniS(kJ_0080), JniS(kJ_0081)) : nullptr;
            jmethodID getMid = listCls ? env->GetMethodID(listCls, JniS(kJ_0047), JniS(kJ_0082)) : nullptr;
            jint n = (sizeMid && getMid && !env->ExceptionCheck()) ? env->CallIntMethod(list, sizeMid) : 0;
            if (env->ExceptionCheck()) LogAndClearException(env, JniS(kJ_0441));
            int kept = 0, total = 0;
            for (jint i = 0; i < n; ++i) {
                jobject entry = env->CallObjectMethod(list, getMid, i);
                if (!entry || env->ExceptionCheck()) {
                    LogAndClearException(env, JniS(kJ_0442));
                    if (entry) env->DeleteLocalRef(entry);
                    continue;
                }
                jobject key = env->CallObjectMethod(entry, keyMid);
                jobject reg = env->CallObjectMethod(entry, valueMid);
                if (env->ExceptionCheck()) {
                    LogAndClearException(env, JniS(kJ_0443));
                    if (key) env->DeleteLocalRef(key);
                    if (reg) env->DeleteLocalRef(reg);
                    env->DeleteLocalRef(entry);
                    continue;
                }
                ++total;
                if (key && reg) {
                    jobject payload = env->CallStaticObjectMethod(tnsCls, serializeMid, reg);
                    if (env->ExceptionCheck()) {
                        LogAndClearException(env, JniS(kJ_0444));
                        payload = nullptr;
                    }
                    if (payload) {
                        env->CallObjectMethod(map, mapPutMid, key, payload);
                        if (env->ExceptionCheck()) LogAndClearException(env, JniS(kJ_0445));
                        env->DeleteLocalRef(payload);
                        ++kept;
                    }
                }
                if (key) env->DeleteLocalRef(key);
                if (reg) env->DeleteLocalRef(reg);
                if (entry) env->DeleteLocalRef(entry);
            }
            if (listCls) env->DeleteLocalRef(listCls);
            LogText(logtext::LT_REGISTRY_04, total, kept);
            if (kept > 0) {
                jobject pkt = env->NewObject(utCls, utCtor, map);
                if (pkt && !env->ExceptionCheck()) {
                    env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, pkt);
                    if (env->ExceptionCheck())
                        LogAndClearException(env, JniS(kJ_0446));
                    else {
                        LogText(logtext::LT_REGISTRY_05, kept);
                        sent = true;
                    }
                } else if (env->ExceptionCheck()) {
                    LogAndClearException(env, JniS(kJ_0447));
                }
                if (pkt) env->DeleteLocalRef(pkt);
            }
        } else if (env->ExceptionCheck()) {
            LogAndClearException(env, JniS(kJ_0448));
        }
    } else {
        LogAndClearException(env, JniS(kJ_0449));
    }

    env->DeleteLocalRef(list);
    if (map) env->DeleteLocalRef(map);
    if (entryCls) env->DeleteLocalRef(entryCls);
    if (tnsCls) env->DeleteLocalRef(tnsCls);
    if (mapCls) env->DeleteLocalRef(mapCls);
    if (utCls) env->DeleteLocalRef(utCls);
    return sent;
}

} // namespace

int StreamRegistryDataToB(JNIEnv* env, jobject ch) {
    jobject mcLoader = GetMinecraftClassLoader(env, g_jvmti);
    if (!mcLoader) {
        LogText(logtext::LT_REGISTRY_06);
        return -1;
    }
    bool ok = EnsureCollectorClass(env, mcLoader);
    if (!ok) {
        LogText(logtext::LT_REGISTRY_07);
        env->DeleteGlobalRef(mcLoader);
        return -1;
    }

    ClearPackets(env);
    g_rdCollecting.store(true, std::memory_order_release);

    auto fail = [&](const char* where) -> int {
        LogAndClearException(env, where);
        ClearPackets(env);
        env->DeleteGlobalRef(mcLoader);
        return -1;
    };

    jobject mc = nullptr, listener = nullptr, frozen = nullptr;
    jobject nbtOps = nullptr, ops = nullptr, empty = nullptr, collector = nullptr;
    jclass mcCls = nullptr, listenerCls = nullptr, nbtCls = nullptr;
    jclass rsCls = nullptr, collsCls = nullptr, regOpsCls = nullptr;
    int count = -1;

    mcCls = LoadClassInLoader(env, mcLoader, "net.minecraft.client.Minecraft");
    jmethodID getInstance = mcCls ? env->GetStaticMethodID(mcCls, JniS(kJ_0167), JniS(kJ_0168)) : nullptr;
    if (getInstance && !env->ExceptionCheck())
        mc = env->CallStaticObjectMethod(mcCls, getInstance);
    jmethodID getConn = mcCls ? env->GetMethodID(mcCls, JniS(kJ_0169), JniS(kJ_0170)) : nullptr;
    if (mc && getConn && !env->ExceptionCheck())
        listener = env->CallObjectMethod(mc, getConn);
    listenerCls = LoadClassInLoader(env, mcLoader, "net.minecraft.client.multiplayer.ClientPacketListener");
    jmethodID regAccess = listenerCls ? env->GetMethodID(listenerCls, JniS(kJ_0171), JniS(kJ_0172)) : nullptr;
    if (listener && regAccess && !env->ExceptionCheck())
        frozen = env->CallObjectMethod(listener, regAccess);
    nbtCls = LoadClassInLoader(env, mcLoader, "net.minecraft.nbt.NbtOps");
    jfieldID instFid = nbtCls ? env->GetStaticFieldID(nbtCls, JniS(kJ_0014), JniS(kJ_0173)) : nullptr;
    if (instFid && !env->ExceptionCheck())
        nbtOps = env->GetStaticObjectField(nbtCls, instFid);
    // Holder-based codecs require a RegistryOps; 1.21.8 moved it to
    // net.minecraft.resources.RegistryOps (not com.mojang.serialization).
    regOpsCls = LoadClassInLoader(env, mcLoader, "net.minecraft.resources.RegistryOps");
    jmethodID regOpsCreate = regOpsCls ? env->GetStaticMethodID(regOpsCls, JniS(kJ_0174),
        JniS(kJ_0175)) : nullptr;
    if (nbtOps && frozen && regOpsCreate && !env->ExceptionCheck())
        ops = env->CallStaticObjectMethod(regOpsCls, regOpsCreate, nbtOps, frozen);
    collsCls = env->FindClass("java/util/Collections");
    jmethodID emptySet = collsCls ? env->GetStaticMethodID(collsCls, JniS(kJ_0176), JniS(kJ_0129)) : nullptr;
    if (emptySet && !env->ExceptionCheck())
        empty = env->CallStaticObjectMethod(collsCls, emptySet);
    rsCls = LoadClassInLoader(env, mcLoader, "net.minecraft.core.RegistrySynchronization");
    jmethodID pack = rsCls ? env->GetStaticMethodID(rsCls, JniS(kJ_0177),
        JniS(kJ_0178)) : nullptr;
    if (!ops || !empty || !pack || env->ExceptionCheck())
        return fail("registry/refs");

    collector = env->NewObject(g_collectorCls, g_collectorCtor);
    if (!collector || env->ExceptionCheck())
        return fail("registry/collector-new");

    env->CallStaticVoidMethod(rsCls, pack, ops, frozen, empty, collector);
    if (env->ExceptionCheck())
        return fail("registry/packRegistries");

    // Protocol: the server MUST answer ServerboundSelectKnownPacks with a
    // ClientboundSelectKnownPacks (usually an empty list) before streaming
    // registry data; some clients disconnect otherwise.
    {
        jmethodID emptyList = collsCls ? env->GetStaticMethodID(collsCls, JniS(kJ_0017), JniS(kJ_0018)) : nullptr;
        jobject emptyL = emptyList ? env->CallStaticObjectMethod(collsCls, emptyList) : nullptr;
        jclass skpCls = LoadClassInLoader(env, mcLoader,
            "net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks");
        jmethodID skpCtor = skpCls ? env->GetMethodID(skpCls, JniS(kJ_0007), JniS(kJ_0016)) : nullptr;
        if (emptyL && skpCtor && !env->ExceptionCheck()) {
            jobject pkt = env->NewObject(skpCls, skpCtor, emptyL);
            if (pkt) {
                if (ch && server.refs.channel.writeAndFlushMid)
                    env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, pkt);
                LogAndClearException(env, JniS(kJ_0450));
                env->DeleteLocalRef(pkt);
            }
        }
        if (emptyL) env->DeleteLocalRef(emptyL);
        if (skpCls) env->DeleteLocalRef(skpCls);
        LogAndClearException(env, JniS(kJ_0451));
    }

    count = 0;
    // v1.2.8.9: 中途写包失败时原来只 break，count 停在已发条数仍 >= 0，
    // 调用方据此认为"注册表下发成功"并立刻发 finishConfig，
    // B 端拿着半套注册表去解析世界，直接断线。这里记下来并对外报 -1。
    bool aborted = false;
    {
        std::lock_guard<std::mutex> lock(g_rdMutex);
        for (jobject p : g_rdPackets) {
            LogRegistryKey(env, p, "->");
            if (ch && server.refs.channel.writeAndFlushMid) {
                env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, p);
                if (env->ExceptionCheck()) {
                    LogAndClearException(env, JniS(kJ_0452));
                    aborted = true;
                    break;
                }
            }
            ++count;
        }
        for (jobject p : g_rdPackets)
            env->DeleteGlobalRef(p);
        g_rdPackets.clear();
    }

    // Send A's tag data to B before ending CONFIGURATION. B decodes registry
    if (!aborted && !SendATagsToB(env, ch, mcLoader, frozen) && server.cachedTagsPacket) {
        jobject tags = env->NewLocalRef(server.cachedTagsPacket);
        env->DeleteGlobalRef(server.cachedTagsPacket);
        server.cachedTagsPacket = nullptr;
        if (tags) {
            if (ch && server.refs.channel.writeAndFlushMid) {
                env->CallObjectMethod(ch, server.refs.channel.writeAndFlushMid, tags);
                if (env->ExceptionCheck())
                    LogAndClearException(env, JniS(kJ_0453));
                else
                    LogText(logtext::LT_REGISTRY_08);
            }
            env->DeleteLocalRef(tags);
        }
    }

    g_rdCollecting.store(false, std::memory_order_release);

    if (collector) env->DeleteLocalRef(collector);
    if (empty) env->DeleteLocalRef(empty);
    if (ops) env->DeleteLocalRef(ops);
    if (nbtOps) env->DeleteLocalRef(nbtOps);
    if (frozen) env->DeleteLocalRef(frozen);
    if (listener) env->DeleteLocalRef(listener);
    if (mc) env->DeleteLocalRef(mc);
    if (mcCls) env->DeleteLocalRef(mcCls);
    if (listenerCls) env->DeleteLocalRef(listenerCls);
    if (nbtCls) env->DeleteLocalRef(nbtCls);
    if (regOpsCls) env->DeleteLocalRef(regOpsCls);
    if (rsCls) env->DeleteLocalRef(rsCls);
    if (collsCls) env->DeleteLocalRef(collsCls);
    env->DeleteGlobalRef(mcLoader);

    LogText(logtext::LT_REGISTRY_09, count);
    return aborted ? -1 : count;
}

} // namespace proxy_server

// =========================================================================
//  原 b_server\bindings.cpp
// =========================================================================
// bindings.cpp — Java 引用缓存（原 b_server.cpp 头部段）



namespace proxy_server {

std::u16string currentServerMotd(JNIEnv* env) {
    std::u16string name, address;
    if (env->PushLocalFrame(8) != JNI_OK) {
        env->ExceptionClear();
        return FormatServerMotd(name, address);
    }
    if (server.refs.minecraftCls && server.refs.mcGetInstanceMid && server.refs.mcGetCurrentServerMid) {
        jobject mc = env->CallStaticObjectMethod(server.refs.minecraftCls, server.refs.mcGetInstanceMid);
        if (mc && !env->ExceptionCheck()) {
            jobject data = env->CallObjectMethod(mc, server.refs.mcGetCurrentServerMid);
            if (data && !env->ExceptionCheck()) {
                auto read = [&](jfieldID field) -> std::u16string {
                    if (!field || env->ExceptionCheck())
                        return {};
                    jstring value = static_cast<jstring>(env->GetObjectField(data, field));
                    if (!value || env->ExceptionCheck())
                        return {};
                    const jsize length = env->GetStringLength(value);
                    const jchar* chars = env->GetStringChars(value, nullptr);
                    if (!chars)
                        return {};
                    std::u16string result(chars, chars + length);
                    env->ReleaseStringChars(value, chars);
                    return result;
                };
                name = read(server.refs.serverDataNameFid);
                address = read(server.refs.serverDataAddressFid);
            }
        }
    }
    if (env->ExceptionCheck())
        env->ExceptionClear();
    env->PopLocalFrame(nullptr);
    return FormatServerMotd(name, address);
}

bool cacheStatusResponse(JNIEnv* env, jobject mcLoader) {
    server.refs.statusClassLoader = env->NewGlobalRef(mcLoader);
    if (!server.refs.statusClassLoader) {
        env->ExceptionClear();
        return false;
    }
    jobject response = BuildStatusResponse(env, mcLoader, currentServerMotd(env));
    if (response) {
        server.refs.statusResponse = env->NewGlobalRef(response);
        env->DeleteLocalRef(response);
    }
    if (!server.refs.statusResponse) {
        LogText(logtext::LT_STATUS_01);
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
        }
    }
    return server.refs.statusResponse != nullptr;
}

bool refreshMidSessionRefs(JNIEnv* env, jobject mcLoader) {
    if (!InstallWorldSnapshot(env, mcLoader))
        return false;
    jclass teleport =
        LoadClassInLoader(env, mcLoader, "net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket");
    if (!teleport)
        return false;
    server.refs.teleportAckId = FindMappedMethod(env, teleport, JniS(kJ_0232), JniS(kJ_0270), JniS(kJ_0081));
    env->DeleteLocalRef(teleport);
    if (!server.refs.teleportAckId) {
        LogAndClearException(env, JniS(kJ_0366));
        return false;
    }

    if (!server.refs.minecraftCls)
        return false;
    server.refs.mcGetConnectionMid = FindMappedMethod(env, server.refs.minecraftCls, "getConnection", "m_91403_",
                                                      JniS(kJ_0170));
    if (!server.refs.mcGetConnectionMid) {
        LogAndClearException(env, JniS(kJ_0367));
        return false;
    }
    jclass listener = loadOrFind(env, mcLoader, "net.minecraft.client.multiplayer.ClientPacketListener",
                                 "Lnet/minecraft/client/multiplayer/ClientPacketListener;");
    if (!listener)
        return false;
    server.refs.cplGetConnectionMid =
        FindMappedMethod(env, listener, JniS(kJ_0169), JniS(kJ_0271), JniS(kJ_0272));
    env->DeleteLocalRef(listener);
    if (!server.refs.cplGetConnectionMid) {
        LogAndClearException(env, JniS(kJ_0368));
        return false;
    }
    return server.refs.mcGetInstanceMid && server.refs.connectionChannelFid && server.refs.channel.pipelineMid;
}

static bool cacheProtocolBindings(JNIEnv* env, jobject mcLoader) {
    // v1.2.8.9: 幂等保护。上一轮部分失败后重试时，下面的 NewGlobalRef 会覆盖
    // 已缓存的值，旧 global ref 再没人引用，等于每次重试漏一批。
    // 关键几个都在就直接复用。
    if (server.refs.connectionCls && server.refs.packetDecoderCls && server.refs.packetEncoderCls &&
        server.refs.varintFrameDecoderCls && server.refs.varintPrependerCls && server.refs.protoPlay &&
        server.refs.loginProtocolsCls && server.refs.statusProtocolsCls && server.refs.configProtocolsCls)
        return true;
    jclass connCls =
        loadOrFind(env, mcLoader, "net.minecraft.network.Connection", "Lnet/minecraft/network/Connection;");
    if (!connCls)
        return false;
    server.refs.connectionCls = static_cast<jclass>(env->NewGlobalRef(connCls));
    server.refs.connectionSendMid =
        findMethodByDescriptor(connCls, JniS(kJ_0273), false);
    server.refs.connectionChannelFid = findFieldByDescriptor(connCls, "Lio/netty/channel/Channel;", false);
    env->DeleteLocalRef(connCls);

    auto cacheProtocolsClass = [&](const char* internal, jclass& clsRef, jfieldID& sbFid, jfieldID& cbFid) {
        jclass c = loadOrFind(env, mcLoader, internal, nullptr);
        if (!c)
            return false;
        clsRef = static_cast<jclass>(env->NewGlobalRef(c));
        sbFid = env->GetStaticFieldID(c, JniS(kJ_0000), JniS(kJ_0001));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        cbFid = env->GetStaticFieldID(c, JniS(kJ_0002), JniS(kJ_0001));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(c);
        return clsRef != nullptr;
    };
    // v1.2.8.9: 原来第 3、4 个实参传的是同一个变量，CLIENTBOUND 的 GetStaticFieldID
    // 会把刚取到的 SERVERBOUND 覆盖掉（虽然后面 3377 行又取了一次兜住）。
    // 改成写进临时变量，不污染已经取对的字段。
    jfieldID handshakeCb = nullptr;
    if (!cacheProtocolsClass("net.minecraft.network.protocol.handshake.HandshakeProtocols",
                             server.refs.handshakeProtocolsCls, server.refs.handshakeServerboundFid,
                             handshakeCb))
        return false;
    // HandshakeProtocols only carries SERVERBOUND (CLIENTBOUND unused).
    server.refs.handshakeServerboundFid = env->GetStaticFieldID(server.refs.handshakeProtocolsCls, JniS(kJ_0000),
                                                                JniS(kJ_0001));
    if (!cacheProtocolsClass("net.minecraft.network.protocol.login.LoginProtocols", server.refs.loginProtocolsCls,
                             server.refs.loginServerboundFid, server.refs.loginClientboundFid))
        return false;
    if (!cacheProtocolsClass("net.minecraft.network.protocol.status.StatusProtocols", server.refs.statusProtocolsCls,
                             server.refs.statusServerboundFid, server.refs.statusClientboundFid))
        return false;
    if (!cacheProtocolsClass("net.minecraft.network.protocol.configuration.ConfigurationProtocols",
                             server.refs.configProtocolsCls, server.refs.configServerboundFid,
                             server.refs.configClientboundFid))
        return false;

    jclass connProtoCls = loadOrFind(env, mcLoader, "net.minecraft.network.ConnectionProtocol",
                                     "Lnet/minecraft/network/ConnectionProtocol;");
    if (!connProtoCls)
        return false;
    server.refs.connectionProtocolCls = static_cast<jclass>(env->NewGlobalRef(connProtoCls));
    jfieldID fPlay = env->GetStaticFieldID(connProtoCls, JniS(kJ_0003), JniS(kJ_0004));
    if (fPlay && !env->ExceptionCheck()) {
        jobject play = env->GetStaticObjectField(connProtoCls, fPlay);
        if (play)
            server.refs.protoPlay = env->NewGlobalRef(play);
        if (play)
            env->DeleteLocalRef(play);
    }
    if (env->ExceptionCheck())
        env->ExceptionClear();
    env->DeleteLocalRef(connProtoCls);
    if (!server.refs.protoPlay)
        return false;

    jclass protoInfoCls = loadOrFind(env, mcLoader, "net.minecraft.network.ProtocolInfo",
                                     "Lnet/minecraft/network/ProtocolInfo;");
    if (!protoInfoCls)
        return false;
    server.refs.protocolInfoIdMid = env->GetMethodID(protoInfoCls, JniS(kJ_0005), JniS(kJ_0006));
    if (env->ExceptionCheck())
        env->ExceptionClear();
    env->DeleteLocalRef(protoInfoCls);

    jclass pdCls = loadOrFind(env, mcLoader, "net.minecraft.network.PacketDecoder", "Lnet/minecraft/network/PacketDecoder;");
    if (!pdCls)
        return false;
    server.refs.packetDecoderCls = static_cast<jclass>(env->NewGlobalRef(pdCls));
    server.refs.packetDecoderCtor = env->GetMethodID(pdCls, JniS(kJ_0007), JniS(kJ_0008));
    server.refs.packetDecoderProtoFid = env->GetFieldID(pdCls, JniS(kJ_0009), JniS(kJ_0001));
    if (env->ExceptionCheck())
        env->ExceptionClear();
    env->DeleteLocalRef(pdCls);

    jclass peCls = loadOrFind(env, mcLoader, "net.minecraft.network.PacketEncoder", "Lnet/minecraft/network/PacketEncoder;");
    if (!peCls)
        return false;
    server.refs.packetEncoderCls = static_cast<jclass>(env->NewGlobalRef(peCls));
    server.refs.packetEncoderCtor = env->GetMethodID(peCls, JniS(kJ_0007), JniS(kJ_0008));
    server.refs.packetEncoderProtoFid = env->GetFieldID(peCls, JniS(kJ_0009), JniS(kJ_0001));
    if (env->ExceptionCheck())
        env->ExceptionClear();
    env->DeleteLocalRef(peCls);

    jclass uiCls = loadOrFind(env, mcLoader, "net.minecraft.network.UnconfiguredPipelineHandler$Inbound",
                              "Lnet/minecraft/network/UnconfiguredPipelineHandler$Inbound;");
    if (uiCls) {
        server.refs.unconfiguredInboundCls = static_cast<jclass>(env->NewGlobalRef(uiCls));
        env->DeleteLocalRef(uiCls);
    }
    jclass uoCls = loadOrFind(env, mcLoader, "net.minecraft.network.UnconfiguredPipelineHandler$Outbound",
                              "Lnet/minecraft/network/UnconfiguredPipelineHandler$Outbound;");
    if (uoCls) {
        server.refs.unconfiguredOutboundCls = static_cast<jclass>(env->NewGlobalRef(uoCls));
        env->DeleteLocalRef(uoCls);
    }

    jclass vfdCls = loadOrFind(env, mcLoader, "net.minecraft.network.Varint21FrameDecoder",
                               "Lnet/minecraft/network/Varint21FrameDecoder;");
    if (!vfdCls)
        return false;
    server.refs.varintFrameDecoderCls = static_cast<jclass>(env->NewGlobalRef(vfdCls));
    server.refs.varintFrameDecoderCtor =
        env->GetMethodID(vfdCls, JniS(kJ_0007), JniS(kJ_0010));
    if (env->ExceptionCheck())
        env->ExceptionClear();
    env->DeleteLocalRef(vfdCls);

    jclass vfpCls = loadOrFind(env, mcLoader, "net.minecraft.network.Varint21LengthFieldPrepender",
                               "Lnet/minecraft/network/Varint21LengthFieldPrepender;");
    if (!vfpCls)
        return false;
    server.refs.varintPrependerCls = static_cast<jclass>(env->NewGlobalRef(vfpCls));
    server.refs.varintPrependerCtor = env->GetMethodID(vfpCls, JniS(kJ_0007), JniS(kJ_0011));
    if (env->ExceptionCheck())
        env->ExceptionClear();
    env->DeleteLocalRef(vfpCls);

    jclass lslCls = loadOrFind(env, mcLoader, "net.minecraft.util.debugchart.LocalSampleLogger",
                               "Lnet/minecraft/util/debugchart/LocalSampleLogger;");
    if (lslCls) {
        server.refs.localSampleLoggerCls = static_cast<jclass>(env->NewGlobalRef(lslCls));
        server.refs.localSampleLoggerCtor = env->GetMethodID(lslCls, JniS(kJ_0007), JniS(kJ_0012));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(lslCls);
    }
    jclass bdmCls = loadOrFind(env, mcLoader, "net.minecraft.network.BandwidthDebugMonitor",
                               "Lnet/minecraft/network/BandwidthDebugMonitor;");
    if (bdmCls) {
        server.refs.bandwidthMonitorCls = static_cast<jclass>(env->NewGlobalRef(bdmCls));
        server.refs.bandwidthMonitorCtor =
            env->GetMethodID(bdmCls, JniS(kJ_0007), JniS(kJ_0013));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(bdmCls);
    }

    jclass intentCls = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.handshake.ClientIntent",
                                  "Lnet/minecraft/network/protocol/handshake/ClientIntent;");
    if (intentCls) {
        server.refs.clientIntentCls = static_cast<jclass>(env->NewGlobalRef(intentCls));
        auto readIntent = [&](const char* n) -> jobject {
            jfieldID f = env->GetStaticFieldID(intentCls, n, "Lnet/minecraft/network/protocol/handshake/ClientIntent;");
            if (!f)
                return nullptr;
            jobject v = env->GetStaticObjectField(intentCls, f);
            return v ? env->NewGlobalRef(v) : nullptr;
        };
        server.refs.clientIntentLogin = readIntent("LOGIN");
        server.refs.clientIntentStatus = readIntent("STATUS");
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(intentCls);
    }

    jclass fcfg = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket",
                             "Lnet/minecraft/network/protocol/configuration/ClientboundFinishConfigurationPacket;");
    if (fcfg) {
        jfieldID f = env->GetStaticFieldID(
            fcfg, JniS(kJ_0014), JniS(kJ_0015));
        if (f && !env->ExceptionCheck()) {
            jobject inst = env->GetStaticObjectField(fcfg, f);
            if (inst)
                server.refs.finishConfigInstance = env->NewGlobalRef(inst);
            if (inst)
                env->DeleteLocalRef(inst);
        }
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(fcfg);
    }

    // 1.21.8: the server sends its known-packs list first during CONFIGURATION.
    // ViaFabricPlus (1.21.11 -> 1.21.8) waits for this packet; send an empty
    // list so vanilla clients skip KnownPacks and Via clients can negotiate.
    jclass skp = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks",
                            "Lnet/minecraft/network/protocol/configuration/ClientboundSelectKnownPacks;");
    if (skp) {
        server.refs.selectKnownPacksCls = static_cast<jclass>(env->NewGlobalRef(skp));
        jmethodID skpCtor = env->GetMethodID(skp, JniS(kJ_0007), JniS(kJ_0016));
        if (skpCtor && !env->ExceptionCheck())
            server.refs.selectKnownPacksCtor = skpCtor;
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(skp);
    }
    jclass colls = env->FindClass("java/util/Collections");
    if (colls) {
        server.refs.collectionsCls = static_cast<jclass>(env->NewGlobalRef(colls));
        jmethodID el = env->GetStaticMethodID(colls, JniS(kJ_0017), JniS(kJ_0018));
        if (el && !env->ExceptionCheck())
            server.refs.emptyListMid = el;
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(colls);
    }

    // 1.21.8: A's tag data (ClientboundUpdateTagsPacket) is cached during
    // CONFIGURATION and forwarded to B after the registry stream, so B can
    // decode registry entries that reference tags (enchantments etc.).
    jclass ut = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket",
                           "Lnet/minecraft/network/protocol/common/ClientboundUpdateTagsPacket;");
    if (ut) {
        server.refs.updateTagsPacketCls = static_cast<jclass>(env->NewGlobalRef(ut));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(ut);
    }
    // 1.3.6.9: A 的实体生成包类 + 取 id 的方法，供上面那套缓存识别与去重。
    {
        jclass ae = loadOrFind(env, mcLoader,
                               "net.minecraft.network.protocol.game.ClientboundAddEntityPacket",
                               "Lnet/minecraft/network/protocol/game/ClientboundAddEntityPacket;");
        if (ae) {
            server.refs.addEntityPacketCls = static_cast<jclass>(env->NewGlobalRef(ae));
            jmethodID gid = env->GetMethodID(ae, "getId", "()I");
            if (!gid && env->ExceptionCheck()) {
                env->ExceptionClear();
                gid = env->GetMethodID(ae, "b", "()I");
            }
            if (env->ExceptionCheck())
                env->ExceptionClear();
            server.refs.addEntityIdMid = gid;
            env->DeleteLocalRef(ae);
            if (!server.refs.addEntityPacketCls || !server.refs.addEntityIdMid)
                LogText(logtext::LT_ENTCACHE_03, "getId");
        } else {
            LogText(logtext::LT_ENTCACHE_03, "ClientboundAddEntityPacket");
        }
    }
    // ClientboundRegistryDataPacket: Via clients reject ClientboundFinishConfiguration
    jclass rdp = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket",
                            "Lnet/minecraft/network/protocol/configuration/ClientboundRegistryDataPacket;");
    if (rdp) {
        server.refs.registryDataCls = static_cast<jclass>(env->NewGlobalRef(rdp));
        jmethodID rc = env->GetMethodID(rdp, JniS(kJ_0007), JniS(kJ_0019));
        if (rc && !env->ExceptionCheck())
            server.refs.registryDataCtor = rc;
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(rdp);
    }
    jclass regs = loadOrFind(env, mcLoader, "net.minecraft.core.registries.Registries",
                             "Lnet/minecraft/core/registries/Registries;");
    if (regs) {
        server.refs.registriesCls = static_cast<jclass>(env->NewGlobalRef(regs));
        jfieldID wf = env->GetStaticFieldID(regs, JniS(kJ_0020), JniS(kJ_0021));
        if (wf && !env->ExceptionCheck())
            server.refs.wolfSoundVariantFid = wf;
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(regs);
    }

    return server.refs.packetDecoderCls && server.refs.packetEncoderCls && server.refs.varintFrameDecoderCls &&
           server.refs.varintPrependerCls && server.refs.loginProtocolsCls && server.refs.statusProtocolsCls &&
           server.refs.configProtocolsCls && server.refs.protoPlay && server.refs.packetDecoderCtor &&
           server.refs.packetEncoderCtor;
}

static bool cacheChannelBindings(JNIEnv* env, jobject mcLoader) {
    jclass chCls = loadOrFind(env, mcLoader, "io.netty.channel.Channel", "Lio/netty/channel/Channel;");
    if (!chCls)
        return false;
    server.refs.channel.channelCls = static_cast<jclass>(env->NewGlobalRef(chCls));
    server.refs.channel.pipelineMid = env->GetMethodID(chCls, JniS(kJ_0022), JniS(kJ_0023));
    server.refs.channel.writeAndFlushMid =
        env->GetMethodID(chCls, JniS(kJ_0024), JniS(kJ_0025));
    server.refs.channel.attrMid =
        env->GetMethodID(chCls, JniS(kJ_0026), JniS(kJ_0027));
    server.refs.channel.configMid = env->GetMethodID(chCls, JniS(kJ_0028), JniS(kJ_0029));
    server.refs.channel.closeMid = env->GetMethodID(chCls, JniS(kJ_0030), JniS(kJ_0031));
    if (env->ExceptionCheck())
        env->ExceptionClear();
    env->DeleteLocalRef(chCls);

    jclass contextCls = LoadClassInLoader(env, mcLoader, "io.netty.channel.ChannelHandlerContext");
    if (!contextCls)
        return false;
    server.refs.contextChannelMid = env->GetMethodID(contextCls, JniS(kJ_0032), JniS(kJ_0033));
    env->DeleteLocalRef(contextCls);
    if (!server.refs.contextChannelMid || env->ExceptionCheck())
        return false;

    jclass cfgCls = loadOrFind(env, mcLoader, "io.netty.channel.ChannelConfig", "Lio/netty/channel/ChannelConfig;");
    if (cfgCls) {
        server.refs.channel.configSetOptionMid =
            env->GetMethodID(cfgCls, JniS(kJ_0034), JniS(kJ_0035));
        server.refs.channel.configSetAutoReadMid =
            env->GetMethodID(cfgCls, JniS(kJ_0036), JniS(kJ_0037));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(cfgCls);
    }
    jclass optCls = loadOrFind(env, mcLoader, "io.netty.channel.ChannelOption", "Lio/netty/channel/ChannelOption;");
    if (optCls) {
        jfieldID f = env->GetStaticFieldID(optCls, JniS(kJ_0038), JniS(kJ_0039));
        if (f) {
            jobject v = env->GetStaticObjectField(optCls, f);
            if (v)
                server.refs.channel.tcpNoDelayOption = env->NewGlobalRef(v);
        }
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(optCls);
    }
    jclass boolCls = env->FindClass("java/lang/Boolean");
    if (boolCls) {
        jfieldID f = env->GetStaticFieldID(boolCls, JniS(kJ_0040), JniS(kJ_0041));
        if (f) {
            jobject v = env->GetStaticObjectField(boolCls, f);
            if (v)
                server.refs.channel.booleanTrue = env->NewGlobalRef(v);
        }
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(boolCls);
    }

    jclass pipCls = loadOrFind(env, mcLoader, "io.netty.channel.ChannelPipeline", "Lio/netty/channel/ChannelPipeline;");
    if (!pipCls)
        return false;
    server.refs.pipeline.pipelineCls = static_cast<jclass>(env->NewGlobalRef(pipCls));
    server.refs.pipeline.addLastMid = env->GetMethodID(
        pipCls, JniS(kJ_0042), JniS(kJ_0043));
    server.refs.pipeline.addBeforeMid =
        env->GetMethodID(pipCls, JniS(kJ_0044), JniS(kJ_0043));
    server.refs.pipeline.removeNameMid =
        env->GetMethodID(pipCls, JniS(kJ_0045), JniS(kJ_0046));
    server.refs.pipeline.getHandlerMid =
        env->GetMethodID(pipCls, JniS(kJ_0047), JniS(kJ_0046));
    server.refs.pipeline.getClassMid =
        env->GetMethodID(pipCls, JniS(kJ_0047), JniS(kJ_0048));
    server.refs.pipeline.replaceMid =
        env->GetMethodID(pipCls, JniS(kJ_0049),
                         JniS(kJ_0050));
    if (env->ExceptionCheck())
        env->ExceptionClear();
    env->DeleteLocalRef(pipCls);

    jclass attrCls = loadOrFind(env, mcLoader, "io.netty.util.Attribute", "Lio/netty/util/Attribute;");
    if (!attrCls)
        return false;
    server.refs.pipeline.attributeCls = static_cast<jclass>(env->NewGlobalRef(attrCls));
    server.refs.pipeline.attributeSetMid = env->GetMethodID(attrCls, JniS(kJ_0051), JniS(kJ_0052));
    env->DeleteLocalRef(attrCls);
    return true;
}

static void cachePlayerBindings(JNIEnv* env, jobject mcLoader) {
    jclass gpCls = loadOrFind(env, mcLoader, "com.mojang.authlib.GameProfile", "Lcom/mojang/authlib/GameProfile;");
    if (gpCls) {
        server.refs.gameProfileCls = static_cast<jclass>(env->NewGlobalRef(gpCls));
        server.refs.gameProfileCtor = env->GetMethodID(gpCls, JniS(kJ_0007), JniS(kJ_0053));

        server.refs.gameProfileGetNameMid = env->GetMethodID(gpCls, JniS(kJ_0054), JniS(kJ_0055));
        server.refs.gameProfileGetPropsMid =
            env->GetMethodID(gpCls, JniS(kJ_0056), JniS(kJ_0057));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(gpCls);
    }

    jclass mcCls = loadOrFind(env, mcLoader, "net.minecraft.client.Minecraft", "Lnet/minecraft/client/Minecraft;");
    if (mcCls) {
        server.refs.minecraftCls = static_cast<jclass>(env->NewGlobalRef(mcCls));
        server.refs.mcGetInstanceMid = findMethodByDescriptor(mcCls, JniS(kJ_0168), true);
        server.refs.mcGetGameProfileMid =
            findMethodByDescriptor(mcCls, JniS(kJ_0274), false);
        server.refs.mcGetUserMid = findMethodByDescriptor(mcCls, JniS(kJ_0275), false);
        server.refs.mcGetCurrentServerMid =
            env->GetMethodID(mcCls, JniS(kJ_0058), JniS(kJ_0059));
        if (!server.refs.mcGetCurrentServerMid) {
            env->ExceptionClear();
            server.refs.mcGetCurrentServerMid =
                env->GetMethodID(mcCls, JniS(kJ_0060), JniS(kJ_0059));
        }
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(mcCls);
    }
    jclass gameTypeCls =
        loadOrFind(env, mcLoader, "net.minecraft.world.level.GameType", "Lnet/minecraft/world/level/GameType;");
    if (gameTypeCls) {
        jfieldID f = env->GetStaticFieldID(gameTypeCls, JniS(kJ_0061), JniS(kJ_0062));
        if (f && !env->ExceptionCheck()) {
            jobject v = env->GetStaticObjectField(gameTypeCls, f);
            if (v)
                server.refs.piu.gameTypeSurvival = env->NewGlobalRef(v);
            if (v)
                env->DeleteLocalRef(v);
        }
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(gameTypeCls);
    }
    jclass serverData = LoadClassInLoader(env, mcLoader, "net.minecraft.client.multiplayer.ServerData");
    if (serverData) {
        auto field = [&](const char* named, const char* srg) {
            jfieldID id = env->GetFieldID(serverData, named, "Ljava/lang/String;");
            if (!id) {
                env->ExceptionClear();
                id = env->GetFieldID(serverData, srg, "Ljava/lang/String;");
            }
            if (env->ExceptionCheck())
                env->ExceptionClear();
            return id;
        };
        server.refs.serverDataNameFid = field("name", "f_105362_");
        server.refs.serverDataAddressFid = field("ip", "f_105363_");
        env->DeleteLocalRef(serverData);
    }
    jclass userCls = loadOrFind(env, mcLoader, "net.minecraft.client.User", "Lnet/minecraft/client/User;");
    if (userCls) {
        server.refs.userCls = static_cast<jclass>(env->NewGlobalRef(userCls));
        server.refs.userGetProfileIdMid = findMethodByDescriptor(userCls, JniS(kJ_0276), false);

        server.refs.userGetGameProfileMid =
            findMethodByDescriptor(userCls, JniS(kJ_0274), false);
        env->DeleteLocalRef(userCls);
    }
}

static void cacheBufferBindings(JNIEnv* env, jobject mcLoader) {
    jclass fbbCls =
        loadOrFind(env, mcLoader, "net.minecraft.network.FriendlyByteBuf", "Lnet/minecraft/network/FriendlyByteBuf;");
    if (fbbCls) {
        server.refs.friendlyBufCls = static_cast<jclass>(env->NewGlobalRef(fbbCls));
        server.refs.friendlyBufCtor = env->GetMethodID(fbbCls, JniS(kJ_0007), JniS(kJ_0063));

        server.refs.fbbWriteByteMid = env->GetMethodID(fbbCls, JniS(kJ_0064), JniS(kJ_0065));
        server.refs.fbbWriteBooleanMid = env->GetMethodID(fbbCls, JniS(kJ_0066), JniS(kJ_0067));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        server.refs.fbbWriteVarIntMid =
            findMethodByDescriptor(fbbCls, JniS(kJ_0277), false);
        server.refs.fbbWriteUUIDMid =
            findMethodByDescriptor(fbbCls, JniS(kJ_0278), false);
        server.refs.fbbWriteUtfMid =
            findMethodByDescriptor(fbbCls, JniS(kJ_0279), false);
        server.refs.fbbWriteGpPropsMid =
            findMethodByDescriptor(fbbCls, JniS(kJ_0280), false);
        env->DeleteLocalRef(fbbCls);
    }
    jclass unpCls = loadOrFind(env, mcLoader, "io.netty.buffer.Unpooled", "Lio/netty/buffer/Unpooled;");
    if (unpCls) {
        server.refs.unpooledCls = static_cast<jclass>(env->NewGlobalRef(unpCls));
        server.refs.unpooledBufferMid = env->GetStaticMethodID(unpCls, JniS(kJ_0068), JniS(kJ_0069));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(unpCls);
    }
}

static void cachePlayerPacketBindings(JNIEnv* env, jobject mcLoader) {
    jclass piuCls = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket",
                               "Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket;");
    if (piuCls) {
        server.refs.piu.packetCls = static_cast<jclass>(env->NewGlobalRef(piuCls));
        server.refs.piu.bufCtor =
            env->GetMethodID(piuCls, JniS(kJ_0007), JniS(kJ_0070));
        server.refs.piu.ctor = env->GetMethodID(piuCls, JniS(kJ_0007), JniS(kJ_0071));
        server.refs.piu.actionsMid = env->GetMethodID(piuCls, JniS(kJ_0072), JniS(kJ_0073));
        if (env->ExceptionCheck())
            env->ExceptionClear();

        static const char* const kPacketWriteExcl[] = {"<init>"};
        server.refs.piu.writeMid = findMethodByDescriptorExcept(
            piuCls, JniS(kJ_0070), false, kPacketWriteExcl, 1);

        jmethodID listMids[2] = {nullptr, nullptr};
        int nList = findMethodsByDescriptor(piuCls, JniS(kJ_0018), false, listMids, 2);
        server.refs.piu.entriesMidA = listMids[0];
        server.refs.piu.entriesMidB = listMids[1];
        LogText(logtext::LT_PIU_01, nList);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(piuCls);
    }

    jclass piEntryCls =
        loadOrFind(env, mcLoader, "net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket$Entry",
                   "Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket$Entry;");
    if (piEntryCls) {
        server.refs.piu.entryCls = static_cast<jclass>(env->NewGlobalRef(piEntryCls));
        server.refs.piu.entryProfileIdMid = findMethodByDescriptor(piEntryCls, JniS(kJ_0276), false);
        server.refs.piu.entryGameModeMid =
            findMethodByDescriptor(piEntryCls, JniS(kJ_0281), false);
        static const char* const kHashExcl[] = {"hashCode"};
        server.refs.piu.entryLatencyMid = findMethodByDescriptorExcept(piEntryCls, JniS(kJ_0081), false, kHashExcl, 1);
        server.refs.piu.entryDisplayNameMid =
            findMethodByDescriptor(piEntryCls, JniS(kJ_0282), false);
        server.refs.piu.entryCtor = env->GetMethodID(
            piEntryCls, JniS(kJ_0007),
            JniS(kJ_0074));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(piEntryCls);
    }

    jclass actionCls = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket$Action",
                                  "Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket$Action;");
    if (actionCls) {
        server.refs.piu.actionCls = static_cast<jclass>(env->NewGlobalRef(actionCls));
        auto readAction = [&](const char* n) -> jobject {
            jfieldID f = env->GetStaticFieldID(
                actionCls, n, "Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket$Action;");
            if (!f)
                return nullptr;
            jobject v = env->GetStaticObjectField(actionCls, f);
            return v ? env->NewGlobalRef(v) : nullptr;
        };
        server.refs.piu.actionAddPlayer = readAction("ADD_PLAYER");
        server.refs.piu.actionUpdateGameMode = readAction("UPDATE_GAME_MODE");
        server.refs.piu.actionUpdateListed = readAction("UPDATE_LISTED");
        server.refs.piu.actionUpdateLatency = readAction("UPDATE_LATENCY");
        server.refs.piu.actionUpdateDisplayName = readAction("UPDATE_DISPLAY_NAME");
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(actionCls);
    }

    jclass enumSetClsL = env->FindClass("java/util/EnumSet");
    if (enumSetClsL) {
        server.refs.piu.enumSetCls = static_cast<jclass>(env->NewGlobalRef(enumSetClsL));
        server.refs.piu.enumSetNoneOfMid = env->GetStaticMethodID(enumSetClsL, JniS(kJ_0075), JniS(kJ_0076));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(enumSetClsL);
    }
    jclass collectionClsL = env->FindClass("java/util/Collection");
    if (collectionClsL) {
        server.refs.piu.collectionCls = static_cast<jclass>(env->NewGlobalRef(collectionClsL));
        server.refs.piu.collectionContainsMid = env->GetMethodID(collectionClsL, JniS(kJ_0077), JniS(kJ_0078));
        server.refs.piu.collectionAddMid = env->GetMethodID(collectionClsL, JniS(kJ_0079), JniS(kJ_0078));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(collectionClsL);
    }
    jclass arrayListClsL = env->FindClass("java/util/ArrayList");
    if (arrayListClsL) {
        server.refs.piu.arrayListCls = static_cast<jclass>(env->NewGlobalRef(arrayListClsL));
        server.refs.piu.arrayListCtor = env->GetMethodID(arrayListClsL, JniS(kJ_0007), JniS(kJ_0011));
        server.refs.piu.arrayListAddMid = env->GetMethodID(arrayListClsL, JniS(kJ_0079), JniS(kJ_0078));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(arrayListClsL);
    }

    jclass gameTypeCls =
        loadOrFind(env, mcLoader, "net.minecraft.world.level.GameType", "Lnet/minecraft/world/level/GameType;");
    if (gameTypeCls) {
        static const char* const kIdExcl[] = {"ordinal", "hashCode"};
        server.refs.piu.gameTypeGetIdMid = findMethodByDescriptorExcept(gameTypeCls, JniS(kJ_0081), false, kIdExcl, 2);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(gameTypeCls);
    }

    if (server.refs.friendlyBufCls) {
        server.refs.piu.fbbWriteComponentMid = findMethodByDescriptor(
            server.refs.friendlyBufCls,
            JniS(kJ_0283), false);
    }

    jclass listCls = env->FindClass("java/util/List");
    if (listCls) {
        server.refs.piu.listSizeMid = env->GetMethodID(listCls, JniS(kJ_0080), JniS(kJ_0081));
        server.refs.piu.listGetMid = env->GetMethodID(listCls, JniS(kJ_0047), JniS(kJ_0082));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(listCls);
    }

    {
        jclass bbCls = loadOrFind(env, mcLoader, "io.netty.buffer.ByteBuf", "Lio/netty/buffer/ByteBuf;");
        if (bbCls) {
            server.refs.piu.byteBufGetByteMid = env->GetMethodID(bbCls, JniS(kJ_0083), JniS(kJ_0084));
            server.refs.byteBufWriteByteMid = env->GetMethodID(bbCls, JniS(kJ_0064), JniS(kJ_0065));
            server.refs.byteBufWriteBytesMid =
                env->GetMethodID(bbCls, JniS(kJ_0085), JniS(kJ_0086));
            server.refs.byteBufWriterIndexMid = env->GetMethodID(bbCls, JniS(kJ_0087), JniS(kJ_0081));
            server.refs.byteBufReleaseMid = env->GetMethodID(bbCls, JniS(kJ_0088), JniS(kJ_0089));
            if (env->ExceptionCheck())
                env->ExceptionClear();
            env->DeleteLocalRef(bbCls);
        }
    }

    jclass cpp = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket",
                            "Lnet/minecraft/network/protocol/common/ClientboundCustomPayloadPacket;");
    if (cpp) {
        server.refs.customPayloadPacketCls = static_cast<jclass>(env->NewGlobalRef(cpp));
        env->DeleteLocalRef(cpp);
    }

    jclass sptCls = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket",
                               "Lnet/minecraft/network/protocol/game/ClientboundSetPlayerTeamPacket;");
    if (sptCls) {
        server.refs.setPlayerTeamPacketCls = static_cast<jclass>(env->NewGlobalRef(sptCls));
        server.refs.setPlayerTeamCtor = env->GetMethodID(sptCls, JniS(kJ_0007),
            JniS(kJ_0090));
        if (env->ExceptionCheck()) env->ExceptionClear();
        server.refs.setPlayerTeamParametersFid = findFieldByDescriptor(sptCls, "Ljava/util/Optional;", false);
        server.refs.setPlayerTeamMethodFid = findFieldByDescriptor(sptCls, "I", false);
        server.refs.setPlayerTeamNameFid = findFieldByDescriptor(sptCls, "Ljava/lang/String;", false);
        server.refs.setPlayerTeamPlayersFid = findFieldByDescriptor(sptCls, "Ljava/util/Collection;", false);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(sptCls);
    }

    jclass uuidClsL = env->FindClass("java/util/UUID");
    if (uuidClsL) {
        server.refs.uuidGetMsbMid = env->GetMethodID(uuidClsL, JniS(kJ_0091), JniS(kJ_0092));
        server.refs.uuidGetLsbMid = env->GetMethodID(uuidClsL, JniS(kJ_0093), JniS(kJ_0092));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(uuidClsL);
    }
    if (env->ExceptionCheck())
        env->ExceptionClear();
}

static void cacheLoginStatusBindings(JNIEnv* env, jobject mcLoader) {
    jclass lfp = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket",
                            "Lnet/minecraft/network/protocol/login/ClientboundLoginFinishedPacket;");
    if (lfp) {
        server.refs.loginFinishedPacketCls = static_cast<jclass>(env->NewGlobalRef(lfp));

        server.refs.loginFinishedPacketCtor = findMethodByDescriptor(lfp, JniS(kJ_0284), false);
        env->DeleteLocalRef(lfp);
    }

    jclass hello = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.login.ServerboundHelloPacket",
                              "Lnet/minecraft/network/protocol/login/ServerboundHelloPacket;");
    if (hello) {
        server.refs.helloPacketCls = static_cast<jclass>(env->NewGlobalRef(hello));
        server.refs.helloPacketNameFid = findFieldByDescriptor(hello, "Ljava/lang/String;", false);
        env->DeleteLocalRef(hello);
    }

    jclass intent = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.handshake.ClientIntentionPacket",
                               "Lnet/minecraft/network/protocol/handshake/ClientIntentionPacket;");
    if (intent) {
        server.refs.intentPacketCls = static_cast<jclass>(env->NewGlobalRef(intent));
        server.refs.intentionPacketIntentFid =
            findFieldByDescriptor(intent, "Lnet/minecraft/network/protocol/handshake/ClientIntent;", false);
        env->DeleteLocalRef(intent);
    }

    jclass sReq = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.status.ServerboundStatusRequestPacket",
                             "Lnet/minecraft/network/protocol/status/ServerboundStatusRequestPacket;");
    if (sReq) {
        server.refs.statusRequestPacketCls = static_cast<jclass>(env->NewGlobalRef(sReq));
        env->DeleteLocalRef(sReq);
    }

    jclass pReq = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.ping.ServerboundPingRequestPacket",
                             "Lnet/minecraft/network/protocol/ping/ServerboundPingRequestPacket;");
    if (pReq) {
        server.refs.pingRequestPacketCls = static_cast<jclass>(env->NewGlobalRef(pReq));
        server.refs.pingRequestPacketTimeFid = findFieldByDescriptor(pReq, "J", false);
        env->DeleteLocalRef(pReq);
    }

    jclass pong = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.ping.ClientboundPongResponsePacket",
                             "Lnet/minecraft/network/protocol/ping/ClientboundPongResponsePacket;");
    if (pong) {
        server.refs.pongResponsePacketCls = static_cast<jclass>(env->NewGlobalRef(pong));
        server.refs.pongResponsePacketCtor = findMethodByDescriptor(pong, JniS(kJ_0140), false);
        env->DeleteLocalRef(pong);
    }
}

static void cacheBundleBindings(JNIEnv* env, jobject mcLoader) {
    jclass cbp = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.game.ClientboundBundlePacket",
                            "Lnet/minecraft/network/protocol/game/ClientboundBundlePacket;");
    if (cbp) {
        server.refs.bundlePacketCls = static_cast<jclass>(env->NewGlobalRef(cbp));
        jclass bp = loadOrFind(env, mcLoader, "net.minecraft.network.protocol.BundlePacket",
                               "Lnet/minecraft/network/protocol/BundlePacket;");
        if (bp) {
            server.refs.bundleSubPacketsMid = findMethodByDescriptor(bp, JniS(kJ_0285), false);
            env->DeleteLocalRef(bp);
        }
        env->DeleteLocalRef(cbp);
    } else {
        LogText(logtext::LT_BSERVER_02);
    }
    jclass iterableCls = env->FindClass("java/lang/Iterable");
    if (iterableCls) {
        server.refs.iterableIteratorMid = env->GetMethodID(iterableCls, JniS(kJ_0094), JniS(kJ_0095));
        env->DeleteLocalRef(iterableCls);
    }
    jclass iteratorCls = env->FindClass("java/util/Iterator");
    if (iteratorCls) {
        server.refs.iteratorHasNextMid = env->GetMethodID(iteratorCls, JniS(kJ_0096), JniS(kJ_0089));
        server.refs.iteratorNextMid = env->GetMethodID(iteratorCls, JniS(kJ_0097), JniS(kJ_0098));
        env->DeleteLocalRef(iteratorCls);
    }
    if (env->ExceptionCheck())
        env->ExceptionClear();

    jclass uuidCls = env->FindClass("java/util/UUID");
    if (uuidCls) {
        server.refs.uuidCls = static_cast<jclass>(env->NewGlobalRef(uuidCls));
        server.refs.uuidNameUuidFromBytesMid =
            env->GetStaticMethodID(uuidCls, JniS(kJ_0099), JniS(kJ_0100));
        env->DeleteLocalRef(uuidCls);
    }
}

// v1.1.1.2: policy rewrite 桥,NoopBridge.makeNoop(Object)Object
// 类在 agent/fabric jar 的 classpath 内，经游戏类加载器可解析；
// 若未加载（如只注入 DLL 未注入 Mod）则重写禁用，转发层降级为 drop。
static void cacheNoopBridgeBindings(JNIEnv* env, jobject mcLoader) {
    jclass nb = loadOrFind(env, mcLoader, "com.twinproxypatch.NoopBridge",
                           "Lcom/twinproxypatch/NoopBridge;", true);
    if (!nb) {
        env->ExceptionClear();
        // v1.1.6.7: NoopBridge 属 B 端 Fabric jar，A 端注入时本来就没有，
        // 属预期缺失,不再每会话刷“policy rewrite disabled”。
        return;
    }
    server.refs.noopBridgeCls = static_cast<jclass>(env->NewGlobalRef(nb));
    server.refs.noopBridgeMakeMid =
        env->GetStaticMethodID(nb, JniS(kJ_0101), JniS(kJ_0102));
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        server.refs.noopBridgeMakeMid = nullptr;
    }
    env->DeleteLocalRef(nb);
    if (!server.refs.noopBridgeCls || !server.refs.noopBridgeMakeMid) {
        // v1.1.6.7: 静默失败，rewrite 规则命中时由转发层提示一次并降级 drop
        if (server.refs.noopBridgeCls) {
            env->DeleteGlobalRef(server.refs.noopBridgeCls);
            server.refs.noopBridgeCls = nullptr;
        }
    }
}

bool cacheJavaRefs(JNIEnv* env, jobject mcLoader) {
    if (!cacheProtocolBindings(env, mcLoader))
        return false;
    if (!cacheChannelBindings(env, mcLoader))
        return false;
    cachePlayerBindings(env, mcLoader);
    cacheBufferBindings(env, mcLoader);
    cachePlayerPacketBindings(env, mcLoader);
    cacheLoginStatusBindings(env, mcLoader);
    cacheBundleBindings(env, mcLoader);
    cacheNoopBridgeBindings(env, mcLoader);

    LogText(logtext::LT_CACHEJAVAREFS_01,
          (void*)server.refs.connectionSendMid, (void*)server.refs.connectionChannelFid,
          (void*)server.refs.packetDecoderCls, (void*)server.refs.packetEncoderCls,
          (void*)server.refs.protoPlay, (void*)server.refs.loginServerboundFid, (void*)server.refs.loginClientboundFid,
          (void*)server.refs.statusServerboundFid, (void*)server.refs.statusClientboundFid,
          (void*)server.refs.configServerboundFid, (void*)server.refs.configClientboundFid,
          (void*)server.refs.loginFinishedPacketCtor, (void*)server.refs.helloPacketNameFid,
          (void*)server.refs.intentionPacketIntentFid, (void*)server.refs.finishConfigInstance);
    if (env->ExceptionCheck())
        env->ExceptionClear();

    cacheStatusResponse(env, mcLoader);
    return server.refs.connectionSendMid && server.refs.connectionChannelFid && server.refs.packetDecoderCls &&
           server.refs.packetEncoderCls && server.refs.varintFrameDecoderCls && server.refs.varintPrependerCls &&
           server.refs.channel.pipelineMid && server.refs.pipeline.addLastMid && server.refs.channel.writeAndFlushMid &&
           server.refs.pipeline.getClassMid && server.refs.pipeline.replaceMid;
}

} // namespace proxy_server
