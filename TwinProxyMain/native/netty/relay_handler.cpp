#include "netty/netty_api.h"
#include "../jni/jni_strings.h"
#include "logging/log_texts.h"

#include "b_server/b_server.h"
#include "jvm/jvm_api.h"
#include "rule_engine/policy_rules.h"
#include "bootstrap/bootstrap_api.h"

#include <atomic>
#include <cstdio>
#include <mutex>
#include <string>
#include <vector>
#include <cstring>

RelayHandler g_relay;

namespace {

#define kSuperInternal (JniS(kJ_0211))
#define kContextInternal (JniS(kJ_0212))
#define kPipelineInternal (JniS(kJ_0213))
#define kHandlerInternal (JniS(kJ_0214))
#define kPromiseInternal (JniS(kJ_0215))

#define kChannelReadDesc (JniS(kJ_0216))
#define kWriteDesc (JniS(kJ_0217))

std::atomic<uint64_t> g_channelSeq{0};

std::mutex g_bypassMu;
std::vector<jobject> g_bypassPending;
std::mutex g_pipelineMu;
std::vector<jweak> g_pipelines;

bool consumeBypassMark(JNIEnv* env, jobject msg) {
    std::lock_guard<std::mutex> lock(g_bypassMu);
    for (size_t i = 0; i < g_bypassPending.size(); ++i) {
        if (env->IsSameObject(g_bypassPending[i], msg)) {
            env->DeleteGlobalRef(g_bypassPending[i]);
            g_bypassPending.erase(g_bypassPending.begin() + i);
            return true;
        }
    }
    return false;
}

void JNICALL Native_RelayChannelRead(JNIEnv* env, jobject, jobject ctx, jobject msg) {
    try {
        RuntimeCallback callback;
        if (!callback) {
            env->CallObjectMethod(ctx, g_relay.netty.fireChannelReadMid, msg);
            if (env->ExceptionCheck())
                env->ExceptionClear();
            return;
        }
        // v1.0.0.7: fireChannelRead 与 ForwardToB 都不再持 dispatchMutex。
        env->CallObjectMethod(ctx, g_relay.netty.fireChannelReadMid, msg);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        BServer_ForwardToB(env, msg);
    } catch (const std::exception& e) {
        LogText(logtext::LT_RELAY_01, e.what());
        LogAndClearException(env, JniS(kJ_0457));
    } catch (...) {
        LogText(logtext::LT_RELAY_02);
        LogAndClearException(env, JniS(kJ_0457));
    }
}

void JNICALL Native_RelayWrite(JNIEnv* env, jobject, jobject ctx, jobject msg, jobject promise) {
    try {
        RuntimeCallback callback;
        if (!callback) {
            env->CallObjectMethod(ctx, g_relay.netty.ctxWriteMid, msg, promise);
            if (env->ExceptionCheck())
                env->ExceptionClear();
            return;
        }
        std::string cls = JniClassName(env, msg);

        bool bypass = consumeBypassMark(env, msg);
        bool allow = bypass || packet_policy::allowFromA(cls, BServer_IsBActive());

        if (allow) {
            env->CallObjectMethod(ctx, g_relay.netty.ctxWriteMid, msg, promise);
        } else {
            if (promise && g_relay.netty.promiseSetSuccessMid) {
                env->CallObjectMethod(promise, g_relay.netty.promiseSetSuccessMid);
            }
            // v1.1.9.0: 丢弃必须由本 handler 释放引用。
            if (msg && g_relay.netty.releaseMid && g_relay.netty.referenceCountUtilCls) {
                if (g_relay.netty.releaseReturnsBool)
                    env->CallStaticBooleanMethod(g_relay.netty.referenceCountUtilCls, g_relay.netty.releaseMid, msg);
                else
                    env->CallStaticVoidMethod(g_relay.netty.referenceCountUtilCls, g_relay.netty.releaseMid, msg);
            }
        }
        if (env->ExceptionCheck())
            env->ExceptionClear();
    } catch (const std::exception& e) {
        LogText(logtext::LT_RELAY_03, e.what());
        LogAndClearException(env, JniS(kJ_0458));
    } catch (...) {
        LogText(logtext::LT_RELAY_04);
        LogAndClearException(env, JniS(kJ_0458));
    }
}

bool defineRelayClass(JNIEnv* env, jobject mcLoader) {
    std::string simple = GenerateRandomClassName(2, 3);
    std::string internal = MakeInternalName(GetTrampolinePackage(), simple);
    std::string dotted = internal;
    for (char& ch : dotted)
        if (ch == '/')
            ch = '.';

    ClassBuilder cb(internal, kSuperInternal, 52);

    u2 superInitRef = cb.methodRef(kSuperInternal, JniS(kJ_0007), JniS(kJ_0011));
    std::vector<u1> ctorCode = {
        0x2A, 0xB7, static_cast<u1>((superInitRef >> 8) & 0xFF), static_cast<u1>(superInitRef & 0xFF), 0xB1,
    };
    cb.addCodedMethod(JniS(kJ_0007), JniS(kJ_0011), ACC_PUBLIC, ctorCode, 1, 1);

    cb.addNativeMethod("channelRead", kChannelReadDesc, ACC_PUBLIC | ACC_NATIVE);
    cb.addNativeMethod("write", kWriteDesc, ACC_PUBLIC | ACC_NATIVE);

    std::vector<u1> bytes = cb.build();

    jclass defined = env->DefineClass(internal.c_str(), mcLoader, reinterpret_cast<const jbyte*>(bytes.data()),
                                      static_cast<jsize>(bytes.size()));
    if (!defined) {
        LogAndClearException(env, JniS(kJ_0459));
        return false;
    }

    JNINativeMethod natives[] = {
        {const_cast<char*>(JniS(kJ_0182)), const_cast<char*>(kChannelReadDesc),
         reinterpret_cast<void*>(&Native_RelayChannelRead)},
        {const_cast<char*>(JniS(kJ_0205)), const_cast<char*>(kWriteDesc), reinterpret_cast<void*>(&Native_RelayWrite)},
    };
    if (env->RegisterNatives(defined, natives, 2) != 0) {
        LogAndClearException(env, JniS(kJ_0460));
        env->DeleteLocalRef(defined);
        return false;
    }

    jmethodID ctor = env->GetMethodID(defined, JniS(kJ_0007), JniS(kJ_0011));
    if (!ctor) {
        LogAndClearException(env, JniS(kJ_0461));
        env->DeleteLocalRef(defined);
        return false;
    }

    g_relay.klass = static_cast<jclass>(env->NewGlobalRef(defined));
    g_relay.ctor = ctor;
    g_relay.internalName = std::move(internal);
    g_relay.dotName = std::move(dotted);
    env->DeleteLocalRef(defined);
    return true;
}

bool cacheNettyRefs(JNIEnv* env, jobject mcLoader) {

    jclass ctxCls = LoadClassInLoader(env, mcLoader, "io.netty.channel.ChannelHandlerContext");
    if (!ctxCls) {
        Dbg("Relay: couldn't load ChannelHandlerContext");
        return false;
    }
    g_relay.netty.contextCls = static_cast<jclass>(env->NewGlobalRef(ctxCls));
    g_relay.netty.pipelineMid = env->GetMethodID(ctxCls, JniS(kJ_0022), JniS(kJ_0023));
    g_relay.netty.fireChannelReadMid =
        env->GetMethodID(ctxCls, JniS(kJ_0203), JniS(kJ_0204));
    g_relay.netty.ctxWriteMid = env->GetMethodID(
        ctxCls, JniS(kJ_0205), JniS(kJ_0206));
    g_relay.netty.ctxWriteFlushMid =
        env->GetMethodID(ctxCls, JniS(kJ_0024), JniS(kJ_0025));
    env->DeleteLocalRef(ctxCls);

    // v1.3.6.8: Channel.pipeline() 单独取。描述符与 ctx.pipeline() 相同，但方法 ID 绑在
    // Channel 接口上；错用 ctxCls 的 ID 去调 NioSocketChannel 会抛 IncompatibleClassChangeError。
    jclass chCls = LoadClassInLoader(env, mcLoader, "io.netty.channel.Channel");
    if (chCls) {
        g_relay.netty.channelCls = static_cast<jclass>(env->NewGlobalRef(chCls));
        g_relay.netty.channelPipelineMid = env->GetMethodID(chCls, JniS(kJ_0022), JniS(kJ_0023));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteLocalRef(chCls);
    }

    jclass pipCls = LoadClassInLoader(env, mcLoader, "io.netty.channel.ChannelPipeline");
    if (!pipCls) {
        Dbg("Relay: couldn't load ChannelPipeline");
        return false;
    }
    g_relay.netty.pipelineCls = static_cast<jclass>(env->NewGlobalRef(pipCls));
    g_relay.netty.addFirstMid = env->GetMethodID(
        pipCls, JniS(kJ_0207), JniS(kJ_0043));
    g_relay.netty.addBeforeMid = env->GetMethodID(
        pipCls, JniS(kJ_0044),
        JniS(kJ_0208));
    env->DeleteLocalRef(pipCls);

    jclass promCls = LoadClassInLoader(env, mcLoader, "io.netty.channel.ChannelPromise");
    if (!promCls) {
        Dbg("Relay: couldn't load ChannelPromise");
        return false;
    }
    g_relay.netty.promiseCls = static_cast<jclass>(env->NewGlobalRef(promCls));
    g_relay.netty.promiseSetSuccessMid = env->GetMethodID(promCls, JniS(kJ_0209), JniS(kJ_0210));
    env->DeleteLocalRef(promCls);

    // v1.1.9.0: ReferenceCountUtil.release(Object) , 丢包时自己释放引用。
    jclass rcuCls = LoadClassInLoader(env, mcLoader, "io.netty.util.ReferenceCountUtil");
    if (rcuCls) {
        g_relay.netty.referenceCountUtilCls = static_cast<jclass>(env->NewGlobalRef(rcuCls));
        g_relay.netty.releaseMid = env->GetStaticMethodID(rcuCls, JniS(kJ_0088), JniS(kJ_0078));
        g_relay.netty.releaseReturnsBool = (g_relay.netty.releaseMid != nullptr);
        if (env->ExceptionCheck() || !g_relay.netty.releaseMid) {
            env->ExceptionClear();
            g_relay.netty.releaseMid = env->GetStaticMethodID(rcuCls, JniS(kJ_0088), JniS(kJ_0052));
            g_relay.netty.releaseReturnsBool = false;
        }
        if (env->ExceptionCheck() || !g_relay.netty.releaseMid) {
            env->ExceptionClear();
            g_relay.netty.releaseMid = nullptr;
            Dbg("Relay: ReferenceCountUtil.release(Object) not found; drop path will not release");
        }
        env->DeleteLocalRef(rcuCls);
    } else {
        env->ExceptionClear();
        Dbg("Relay: ReferenceCountUtil not found; drop path will not release");
    }

    if (!g_relay.netty.pipelineMid || !g_relay.netty.fireChannelReadMid || !g_relay.netty.ctxWriteMid ||
        !g_relay.netty.addFirstMid || !g_relay.netty.addBeforeMid || !g_relay.netty.promiseSetSuccessMid) {
        Dbg("Relay: one or more netty method IDs missing");
        return false;
    }
    return true;
}

} // namespace

void RelayFilter_MarkBypass(JNIEnv* env, jobject packet) {
    if (!env || !packet)
        return;
    jobject gref = env->NewGlobalRef(packet);
    if (!gref)
        return;
    std::lock_guard<std::mutex> lock(g_bypassMu);

    if (g_bypassPending.size() > 256) {
        env->DeleteGlobalRef(g_bypassPending.front());
        g_bypassPending.erase(g_bypassPending.begin());
    }
    g_bypassPending.push_back(gref);
}

bool InstallRelayHandler(JNIEnv* env) {
    if (g_relay.valid())
        return true;
    if (!env)
        return false;

    jobject mcLoader = GetMinecraftClassLoader(env, g_jvmti);
    if (!mcLoader)
        return false;

    bool ok = defineRelayClass(env, mcLoader) && cacheNettyRefs(env, mcLoader);
    env->DeleteGlobalRef(mcLoader);
    return ok;
}

static bool attachHandlerToPipeline(JNIEnv* env, jobject pipeline) {
    std::lock_guard<std::mutex> lock(g_pipelineMu);
    for (auto it = g_pipelines.begin(); it != g_pipelines.end();) {
        if (env->IsSameObject(*it, nullptr)) {
            env->DeleteWeakGlobalRef(*it);
            it = g_pipelines.erase(it);
        } else {
            if (env->IsSameObject(*it, pipeline))
                return true;
            ++it;
        }
    }
    uint64_t seq = ++g_channelSeq;
    char nameBuf[64];
    std::snprintf(nameBuf, sizeof(nameBuf), "proxy_relay_%llu", static_cast<unsigned long long>(seq));
    jstring name = env->NewStringUTF(nameBuf);

    jobject handler = env->NewObject(g_relay.klass, g_relay.ctor);
    if (!handler || env->ExceptionCheck()) {
        LogText(logtext::LT_ATTACH_01);
        env->ExceptionClear();
        env->DeleteLocalRef(name);
        return false;
    }

    jstring base = env->NewStringUTF("packet_handler");
    jobject unused = env->CallObjectMethod(pipeline, g_relay.netty.addBeforeMid, base, name, handler);
    bool addBeforeFailed = env->ExceptionCheck();
    const char* mode;
    if (addBeforeFailed) {
        env->ExceptionClear();
        LogText(logtext::LT_ATTACH_02);
        unused = env->CallObjectMethod(pipeline, g_relay.netty.addFirstMid, name, handler);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            LogText(logtext::LT_ATTACH_03);
            mode = "FAILED";
        } else {
            mode = "HEAD-fallback";
        }
    } else {
        mode = "before-packet_handler";
    }
    LogText(logtext::LT_ATTACH_04, mode, nameBuf, g_relay.dotName.c_str());
    if (std::strcmp(mode, "FAILED") != 0) {
        jweak weak = env->NewWeakGlobalRef(pipeline);
        if (weak)
            g_pipelines.push_back(weak);
    }
    if (unused)
        env->DeleteLocalRef(unused);
    env->DeleteLocalRef(base);
    env->DeleteLocalRef(handler);
    env->DeleteLocalRef(name);
    return std::strcmp(mode, "FAILED") != 0;
}

void RelayHandler_AttachToPipeline(JNIEnv* env, jobject ctx) {
    LogText(logtext::LT_ATTACH_05, (void*)ctx);
    if (!ctx)
        return;
    if (!g_relay.valid()) {
        LogText(logtext::LT_ATTACH_06);
        if (!InstallRelayHandler(env)) {
            LogText(logtext::LT_ATTACH_07);
            return;
        }
    }

    jobject pipeline = env->CallObjectMethod(ctx, g_relay.netty.pipelineMid);
    if (!pipeline || env->ExceptionCheck()) {
        LogText(logtext::LT_ATTACH_08);
        env->ExceptionClear();
        return;
    }
    LogText(logtext::LT_ATTACH_09, (void*)pipeline);
    attachHandlerToPipeline(env, pipeline);
    env->DeleteLocalRef(pipeline);
}

bool RelayHandler_AttachToPipelineObject(JNIEnv* env, jobject pipeline) {
    if (!pipeline)
        return false;
    if (!g_relay.valid()) {
        if (!InstallRelayHandler(env)) {
            LogText(logtext::LT_ATTACHOBJ_01);
            return false;
        }
    }
    return attachHandlerToPipeline(env, pipeline);
}

bool RelayHandler_DetachAll(JNIEnv* env) {
    std::lock_guard<std::mutex> lock(g_pipelineMu);
    std::vector<jweak> pending;
    if (g_relay.netty.pipelineCls) {
        jmethodID remove = env->GetMethodID(g_relay.netty.pipelineCls, JniS(kJ_0045),
                                            JniS(kJ_0048));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        jmethodID get =
            env->GetMethodID(g_relay.netty.pipelineCls, JniS(kJ_0047), JniS(kJ_0048));
        if (env->ExceptionCheck())
            env->ExceptionClear();
        for (jweak weak : g_pipelines) {
            jobject pipeline = env->NewLocalRef(weak);
            bool ok = !env->ExceptionCheck() && (!pipeline || (remove && get));
            if (env->ExceptionCheck())
                env->ExceptionClear();
            if (pipeline && ok) {
                // An earlier removal may have succeeded despite a failed cleanup attempt.
                jobject handler = env->CallObjectMethod(pipeline, get, g_relay.klass);
                ok = !env->ExceptionCheck();
                if (env->ExceptionCheck())
                    env->ExceptionClear();
                if (handler) {
                    env->DeleteLocalRef(handler);
                    handler = env->CallObjectMethod(pipeline, remove, g_relay.klass);
                    ok = !env->ExceptionCheck();
                    if (env->ExceptionCheck())
                        env->ExceptionClear();
                    if (handler)
                        env->DeleteLocalRef(handler);
                }
            }
            if (pipeline)
                env->DeleteLocalRef(pipeline);
            if (ok)
                env->DeleteWeakGlobalRef(weak);
            else
                pending.push_back(weak);
        }
    } else {
        pending.swap(g_pipelines);
    }
    g_pipelines.swap(pending);
    std::lock_guard<std::mutex> bypassLock(g_bypassMu);
    for (jobject packet : g_bypassPending)
        env->DeleteGlobalRef(packet);
    g_bypassPending.clear();
    LogText(logtext::LT_STOP_05, g_pipelines.size());
    return g_pipelines.empty();
}

//  [merged] connection_hook.cpp（原独立编译单元，已并入本文件）

#include <stdexcept>

// v1.2.3.1：JVMTI 能力是否已成功申请。
// 没申请过能力就调 RetransformClasses 必然返回 99（MUST_POSSESS_CAPABILITY），
// 旧 UninstallConnectionHook 会把这个当成"清理失败"，把主循环拖进每秒重试。
static bool g_capsEnabled = false;

namespace {

#define kConnectionInternal (JniS(kJ_0218))
#define kChannelActiveName (JniS(kJ_0180))
#define kChannelActiveDesc (JniS(kJ_0219))

void JNICALL ClassFileLoadHookCallback(
        jvmtiEnv* jvmti,
        JNIEnv*   ,
        jclass    ,
        jobject   ,
        const char* name,
        jobject   ,
        jint      class_data_len,
        const unsigned char* class_data,
        jint*     new_class_data_len,
        unsigned char** new_class_data) {

    RuntimeCallback callback;
    if (!callback || !name) return;

    if (std::strcmp(name, kConnectionInternal) != 0) return;
    LogText(logtext::LT_CLASSFILELOADHOOK_01, name, (int)class_data_len);
    if (!g_hook.valid()) { LogText(logtext::LT_MSG_01); return; }

    try {
        ClassFileEditor ed(class_data, static_cast<size_t>(class_data_len));

        u2 mref = ed.addMethodRef(
            g_hook.internalName,
            "onChannelActive",
            JniS(kJ_0151));

        std::vector<u1> insertion = {
            0x2A,
            0x2B,
            0xB8, static_cast<u1>((mref >> 8) & 0xFF), static_cast<u1>(mref & 0xFF),
        };

        bool ok = ed.prependToMethodCode(
            kChannelActiveName, kChannelActiveDesc,
            insertion, 2);
        if (!ok) {
            LogText(logtext::LT_CHANNELACTIVE_01, kChannelActiveDesc, name);
            return;
        }
        LogText(logtext::LT_PATCHED_01, (unsigned)mref);

        std::vector<u1> patched = ed.serialize();
        unsigned char* buf = nullptr;
        if (jvmti->Allocate(static_cast<jlong>(patched.size()), &buf) != JVMTI_ERROR_NONE) {
            LogText(logtext::LT_JVMTI_01);
            return;
        }
        std::memcpy(buf, patched.data(), patched.size());
        *new_class_data     = buf;
        *new_class_data_len = static_cast<jint>(patched.size());
        LogText(logtext::LT_EMITTED_01, (unsigned)class_data_len,
              (unsigned)patched.size());
    } catch (const std::exception& e) {
        LogText(logtext::LT_EXCEPTION_01, e.what());
    } catch (...) {
        LogText(logtext::LT_UNKNOWN_01);
    }
}

bool EnableCapabilitiesAndCallbacks(jvmtiEnv* jvmti) {
    LogText(logtext::LT_DUMP_01);
    jvmtiCapabilities cap{};
    cap.can_generate_all_class_hook_events = 1;
    cap.can_retransform_classes            = 1;
    cap.can_retransform_any_class          = 1;
    cap.can_redefine_classes               = 1;
    cap.can_redefine_any_class             = 1;
    if (jvmti->AddCapabilities(&cap) != JVMTI_ERROR_NONE) {
        Dbg("Connection hook: AddCapabilities failed");
        return false;
    }
    g_capsEnabled = true;
    LogText(logtext::LT_DUMP_02);

    jvmtiEventCallbacks cb{};
    cb.ClassFileLoadHook = &ClassFileLoadHookCallback;
    if (jvmti->SetEventCallbacks(&cb, sizeof(cb)) != JVMTI_ERROR_NONE) {
        Dbg("Connection hook: SetEventCallbacks failed");
        return false;
    }
    LogText(logtext::LT_DUMP_03);

    if (jvmti->SetEventNotificationMode(
            JVMTI_ENABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr)
        != JVMTI_ERROR_NONE) {
        Dbg("Connection hook: SetEventNotificationMode failed");
        return false;
    }
    LogText(logtext::LT_DUMP_04);
    return true;
}

bool RetransformIfLoaded(JNIEnv* env, jvmtiEnv* jvmti) {
    LogText(logtext::LT_DUMP_05);
    jint count = 0;
    jclass* classes = nullptr;
    if (jvmti->GetLoadedClasses(&count, &classes) != JVMTI_ERROR_NONE) return false;
    LogText(logtext::LT_DUMP_06, (int)count);
    bool ok = true;

    int found = 0, retransformed = 0;
    for (jint i = 0; i < count; ++i) {
        char* sig = nullptr;
        if (jvmti->GetClassSignature(classes[i], &sig, nullptr) != JVMTI_ERROR_NONE) { ok = false; continue; }
        if (sig && std::strcmp(sig, "Lnet/minecraft/network/Connection;") == 0) {
            ++found;
            LogText(logtext::LT_DUMP_07);
            jvmtiError e = jvmti->RetransformClasses(1, &classes[i]);
            if (e == JVMTI_ERROR_NONE) {
                ++retransformed;
                LogText(logtext::LT_DUMP_08);
            } else {
                ok = false;
                LogText(logtext::LT_CONNECTION_01, (int)e);
            }
        }
        if (sig) jvmti->Deallocate(reinterpret_cast<unsigned char*>(sig));
    }
    LogText(logtext::LT_RETRANSFORMIFLOADED_01,
          (int)count, found, retransformed);

    for (jint i = 0; i < count; ++i) env->DeleteLocalRef(classes[i]);
    jvmti->Deallocate(reinterpret_cast<unsigned char*>(classes));
    return ok;
}

}

bool InstallConnectionHook(JNIEnv* env) {
    if (!g_jvmti || !env) return false;
    if (!g_hook.valid()) {
        Dbg("Connection hook: called before HookBridge installed");
        return false;
    }
    if (!EnableCapabilitiesAndCallbacks(g_jvmti)) return false;
    return RetransformIfLoaded(env, g_jvmti);
}

bool UninstallConnectionHook(JNIEnv* env) {
    if (!g_jvmti || !env) return false;
    // v1.2.3.1：能力从未申请 = hook 从未安装，没有任何类被改写过，直接算干净。
    // 旧逻辑硬走 RetransformClasses，必然 err=99 并返回 false，触发死循环。
    if (!g_capsEnabled) return true;
    // Retransformation without our callback restores the JVM's original input.
    if (g_jvmti->SetEventNotificationMode(JVMTI_DISABLE, JVMTI_EVENT_CLASS_FILE_LOAD_HOOK, nullptr)
        != JVMTI_ERROR_NONE) return false;
    if (!RetransformIfLoaded(env, g_jvmti)) return false;
    LogText(logtext::LT_STOP_01);
    return true;
}
