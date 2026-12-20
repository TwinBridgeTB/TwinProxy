#pragma once
// 本目录聚合头：由 bootstrap/anti_debug.h、bootstrap/api_resolver.h、bootstrap/integrity_check.h、bootstrap/random_name.h、b

#include <windows.h>

namespace anti_debug {

// 检测是否正在被调试
// 返回 true = 发现调试器/逆向工具
bool IsBeingDebugged();

// 初始化（在 DLL 入口调用）
void Init();

// 上次检测结果（供日志输出）
bool LastDetected();

} // namespace anti_debug

// ---- [removed] api_resolver.h ----

// ---- [merged] integrity_check.h ----

namespace integrity {

// 计算并存储初始 CRC 值（DLL 加载时调用）
// 注意：必须在 UPX 解压完成后调用
void CaptureInitialCRC();

// 校验当前内存中的代码段 CRC 是否与初始值一致
// 返回 true = 未被修改，正常
// 返回 false = 被修改/打补丁，异常
bool VerifyCRC();

// 上次校验结果
bool LastVerified();

// 编译期嵌入基线（.tpck 节）比对是否通过。
// .tpck 未被 patch（开发构建）时恒为 true。
bool EmbeddedBaselineOK();

// 抹掉内存映像的 PE 头（DOS 头 + NT 头 + 节表前段），阻止内存 dump 后被还原。
// 必须在 CaptureInitialCRC 之后调用。
bool EraseImageHeader();

} // namespace integrity

// ---- [merged] random_name.h -> 已剥离到 obfuscate 单元 ----
#include "../obfuscate/obfuscate.h"

// ---- [merged] runtime_gate.h ----
#include <atomic>
#include <chrono>
#include <mutex>
#include <thread>

// 重要：本 DLL 通过反射注入（ReflectiveLoader）加载，不经过系统 LoadLibrary，

// Stop admits no new work, then waits for callbacks already using session state.
class RuntimeGate {
public:
    bool enter() {
        std::lock_guard<std::mutex> lock(mutex_);
        if (!enabled_.load(std::memory_order_relaxed)) return false;
        ++inFlight_;
        return true;
    }
    void leave() {
        std::lock_guard<std::mutex> lock(mutex_);
        --inFlight_;
    }
    // start() 不使用互斥锁：enabled_ 为原子量。若进程内已有内存损坏导致
    // mutex 卡死，start() 仍能推进，避免注入线程永久挂起。
    void start() {
        enabled_.store(true, std::memory_order_release);
    }
    void stop() {
        enabled_.store(false, std::memory_order_relaxed);
        waitDrained(std::chrono::milliseconds(5000));
    }
    bool stopFor(std::chrono::milliseconds timeout) {
        enabled_.store(false, std::memory_order_relaxed);
        return waitDrained(timeout);
    }
    bool enabled() const {
        return enabled_.load(std::memory_order_acquire);
    }
private:
    bool waitDrained(std::chrono::milliseconds timeout) {
        // 不用 condition_variable（反射注入下全零状态不可用），改为有界轮询。
        auto deadline = std::chrono::steady_clock::now() + timeout;
        for (;;) {
            {
                std::lock_guard<std::mutex> lock(mutex_);
                if (inFlight_ == 0) return true;
            }
            if (std::chrono::steady_clock::now() >= deadline) return false;
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
    }
    mutable std::mutex mutex_;
    std::atomic<bool> enabled_{false};
    unsigned inFlight_ = 0;
};

inline RuntimeGate g_runtimeGate;

class RuntimeCallback {
public:
    RuntimeCallback() : entered_(g_runtimeGate.enter()) {}
    ~RuntimeCallback() { if (entered_) g_runtimeGate.leave(); }
    RuntimeCallback(const RuntimeCallback&) = delete;
    RuntimeCallback& operator=(const RuntimeCallback&) = delete;
    explicit operator bool() const { return entered_; }
private:
    bool entered_;
};

class DeleteKeyEdge {
public:
    bool update(bool down, bool targetForeground) {
        bool pressed = down && !wasDown_ && targetForeground;
        wasDown_ = down;
        return pressed;
    }
private:
    bool wasDown_ = true;
};
