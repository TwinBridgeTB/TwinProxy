// uplink_handler.cpp
// B 发上来的东西不解析、不重造，直接透明转给 S。
//
// 为什么要挂字节层：A 的 decoder 遇到未注册通道（moduiclient:data 这种）只会
// 解出一个不带负载的空壳，数据在解包那一步就没了。所以要在 decoder 之前把原始
// ByteBuf 拿到手，复制出来，再从 A<->S 那条连接的 encoder 后面的 context 写出去。
// 从 encoder 之后写，等于跳过「按 A 的协议表重新编码」这一层，但压缩、加密、
// 长度前缀还在管道里，照样生效，S 收到的就是原始负载。
//
// 只认通道名不认包 ID：B 的 ID 表与 A 不同，靠 ID 判会误伤正常包。

// 标准库头必须排在项目头之前：项目头会拉进 windows.h，
// 之后再 include <mutex> 时 mingw 的 libstdc++ 解析不到 std::mutex
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "netty/netty_api.h"
#include "b_server/b_server.h"
#include "../jni/jni_strings.h"
#include "logging/log_texts.h"
#include "jvm/jvm_api.h"

namespace {

#define kUpSuperInternal (JniS(kJ_0211))
#define kUpReadDesc (JniS(kJ_0216))

struct UplinkState {
    jclass klass = nullptr;
    jmethodID ctor = nullptr;

    jclass byteBufCls = nullptr;
    jmethodID bbGetByte = nullptr;
    jmethodID bbWriterIndex = nullptr;
    jmethodID bbReaderIndex = nullptr;
    jmethodID bbGetBytes = nullptr;

    jclass unpooledCls = nullptr;
    jmethodID wrappedBufferMid = nullptr;
    jmethodID pipelineContextClassMid = nullptr;

    // 兜底：透明转发走不通时，交给 Agent 按官方通道重发
    jclass uplinkCls = nullptr;
    jmethodID uplinkSend = nullptr;
    jmethodID uplinkSetNative = nullptr;
    jmethodID uplinkNoteSwallowed = nullptr;

    std::string internalName;
    std::string dotName;

    bool parseReady() const {
        return byteBufCls && bbGetByte && bbWriterIndex && bbReaderIndex && bbGetBytes && unpooledCls &&
               wrappedBufferMid && pipelineContextClassMid;
    }
    bool attachReady() const { return klass && ctor; }
};

UplinkState g_up;
std::mutex g_upMu;

// 通道名按密文存，运行时解出来，源码和二进制里都不留明文
void buildChannelName(char* out, int cap) {
    static const unsigned char enc[] = {0x37, 0x35, 0x3E, 0x2F, 0x33, 0x39,
                                        0x36, 0x33, 0x3F, 0x34, 0x2E, 0x60,
                                        0x3E, 0x3B, 0x2E, 0x3B};
    const int n = static_cast<int>(sizeof(enc));
    int i = 0;
    for (; i < n && i < cap - 1; ++i)
        out[i] = static_cast<char>(enc[i] ^ 0x5A);
    out[i] = 0;
}

bool readVarint(JNIEnv* env, jobject buf, int* pos, int end, int maxGroup, int* out) {
    int value = 0;
    int shift = 0;
    while (true) {
        if (*pos >= end || shift > maxGroup)
            return false;
        jint b = env->CallByteMethod(buf, g_up.bbGetByte, *pos);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        ++(*pos);
        value |= (b & 0x7F) << shift;
        shift += 7;
        if ((b & 0x80) == 0)
            break;
    }
    *out = value;
    return true;
}

// 透明转发：字节原样从 A<->S 连接写出去。
// 用 encoder 的 context 写，跳过「按 A 协议表重新编码」，直出原始负载。
bool forwardRawToServer(JNIEnv* env, jbyteArray arr) {
    if (!arr || !proxy_server::server.targetConnection || !proxy_server::server.refs.connectionChannelFid)
        return false;
    if (!proxy_server::server.refs.packetEncoderCls)
        return false;

    jobject conn = env->NewLocalRef(proxy_server::server.targetConnection);
    if (!conn || env->ExceptionCheck()) {
        env->ExceptionClear();
        if (conn)
            env->DeleteLocalRef(conn);
        return false;
    }

    bool ok = false;
    jobject channel = env->GetObjectField(conn, proxy_server::server.refs.connectionChannelFid);
    if (channel && !env->ExceptionCheck()) {
        jobject pipe = env->CallObjectMethod(channel, g_relay.netty.pipelineMid);
        if (pipe && !env->ExceptionCheck()) {
            jobject aCtx = env->CallObjectMethod(pipe, g_up.pipelineContextClassMid, proxy_server::server.refs.packetEncoderCls);
            if (aCtx && !env->ExceptionCheck()) {
                jobject buf = env->CallStaticObjectMethod(g_up.unpooledCls, g_up.wrappedBufferMid, arr);
                if (buf && !env->ExceptionCheck()) {
                    env->CallObjectMethod(aCtx, g_relay.netty.ctxWriteMid, buf, nullptr);
                    ok = !env->ExceptionCheck();
                    if (!ok)
                        env->ExceptionClear();
                    env->DeleteLocalRef(buf);
                } else {
                    env->ExceptionClear();
                }
                if (aCtx)
                    env->DeleteLocalRef(aCtx);
            } else {
                env->ExceptionClear();
                if (aCtx)
                    env->DeleteLocalRef(aCtx);
            }
            env->DeleteLocalRef(pipe);
        } else {
            env->ExceptionClear();
            if (pipe)
                env->DeleteLocalRef(pipe);
        }
        env->DeleteLocalRef(channel);
    } else {
        env->ExceptionClear();
        if (channel)
            env->DeleteLocalRef(channel);
    }
    env->DeleteLocalRef(conn);
    return ok;
}

// 就地释放引用计数，这一份不再往下走
void releaseMsg(JNIEnv* env, jobject msg) {
    if (!msg || !g_relay.netty.releaseMid || !g_relay.netty.referenceCountUtilCls)
        return;
    if (g_relay.netty.releaseReturnsBool)
        env->CallStaticBooleanMethod(g_relay.netty.referenceCountUtilCls, g_relay.netty.releaseMid, msg);
    else
        env->CallStaticVoidMethod(g_relay.netty.referenceCountUtilCls, g_relay.netty.releaseMid, msg);
    if (env->ExceptionCheck())
        env->ExceptionClear();
}

// 让 jar 侧把这次吞包记到账上，面板能看到吞了多少
void notifyJarSwallowed(JNIEnv* env) {
    if (!g_up.uplinkCls || !g_up.uplinkNoteSwallowed)
        return;
    env->CallStaticVoidMethod(g_up.uplinkCls, g_up.uplinkNoteSwallowed);
    if (env->ExceptionCheck())
        env->ExceptionClear();
}

// 兜底：Agent 在的话，按官方 moduiclient:data 通道重发一次
bool forwardViaAgent(JNIEnv* env, jbyteArray arr) {
    if (!arr || !g_up.uplinkCls || !g_up.uplinkSend)
        return false;
    // 签名是 ([B)Z，返回 true 表示已入 Agent 队列，false 是队列满/关闭
    jboolean queued = env->CallStaticBooleanMethod(g_up.uplinkCls, g_up.uplinkSend, arr);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    return queued == JNI_TRUE;
}

// 命中返回 true，调用方负责把这个包丢掉，不再往下游传
bool capture(JNIEnv* env, jobject msg) {
    if (!g_up.parseReady() || !msg)
        return false;
    if (!env->IsInstanceOf(msg, g_up.byteBufCls))
        return false;

    jint end = env->CallIntMethod(msg, g_up.bbWriterIndex);
    jint start = env->CallIntMethod(msg, g_up.bbReaderIndex);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    if (end - start < 3)
        return false;

    char want[64];
    buildChannelName(want, sizeof(want));

    int pos = start;
    int ignored = 0;
    if (!readVarint(env, msg, &pos, end, 35, &ignored))
        return false;
    int len = 0;
    if (!readVarint(env, msg, &pos, end, 21, &len))
        return false;
    if (len <= 0 || len > 63 || pos + len > end)
        return false;

    char name[64];
    for (int k = 0; k < len; ++k) {
        jint b = env->CallByteMethod(msg, g_up.bbGetByte, pos + k);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        name[k] = static_cast<char>(b & 0xFF);
    }
    name[len] = 0;
    if (std::strcmp(name, want) != 0)
        return false;

    // 整段复制：包 ID + 通道名 + 负载都要，S 那边需要完整的字节流
    int remain = end - start;
    jbyteArray arr = env->NewByteArray(remain > 0 ? remain : 0);
    if (!arr) {
        env->ExceptionClear();
        return false;
    }
    env->CallObjectMethod(msg, g_up.bbGetBytes, start, arr, 0, remain);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        env->DeleteLocalRef(arr);
        return false;
    }

    bool ok = forwardRawToServer(env, arr);
    if (ok) {
        LogText(logtext::LT_UPLINK_04, remain);
    } else if (forwardViaAgent(env, arr)) {
        LogText(logtext::LT_UPLINK_05, remain);
        ok = true;
    }
    env->DeleteLocalRef(arr);
    return ok;
}

void JNICALL Native_UplinkChannelRead(JNIEnv* env, jobject, jobject ctx, jobject msg) {
    // 这里只负责转发，不负责吞。转完照样往下传，
    // 由 jar 在 decoder 那一层决定吞掉（它认得出这是自己人发的包）。
    // 转发成功后这一份必须就地消失：往下接的是 decoder -> bside，
    // bside 会把这个包按 A 的协议再处理一遍写去 S，那就是双发。
    // 「吞」的物理动作只能在这里做（jar 在 A 进程，够不到这条 B 连接链），
    // 但吞掉多少会记回 jar 的 noteSwallowed，开关仍是 jar 的 nativeForward。
    try {
        if (capture(env, msg)) {
            notifyJarSwallowed(env);
            releaseMsg(env, msg);
            return;
        }
    } catch (...) {
        env->ExceptionClear();
    }
    env->CallObjectMethod(ctx, g_relay.netty.fireChannelReadMid, msg);
    if (env->ExceptionCheck())
        env->ExceptionClear();
}

bool defineUplinkClass(JNIEnv* env, jobject mcLoader) {
    std::string simple = GenerateRandomClassName(2, 3);
    std::string internal = MakeInternalName(GetTrampolinePackage(), simple);
    std::string dotted = internal;
    for (char& ch : dotted)
        if (ch == '/')
            ch = '.';

    ClassBuilder cb(internal, kUpSuperInternal, 52);
    u2 superInitRef = cb.methodRef(kUpSuperInternal, JniS(kJ_0007), JniS(kJ_0011));
    std::vector<u1> ctorCode = {
        0x2A, 0xB7, static_cast<u1>((superInitRef >> 8) & 0xFF), static_cast<u1>(superInitRef & 0xFF), 0xB1,
    };
    cb.addCodedMethod(JniS(kJ_0007), JniS(kJ_0011), ACC_PUBLIC, ctorCode, 1, 1);
    cb.addNativeMethod(JniS(kJ_0182), kUpReadDesc, ACC_PUBLIC | ACC_NATIVE);

    std::vector<u1> bytes = cb.build();
    jclass defined = env->DefineClass(internal.c_str(), mcLoader, reinterpret_cast<const jbyte*>(bytes.data()),
                                      static_cast<jsize>(bytes.size()));
    if (!defined) {
        LogAndClearException(env, JniS(kJ_0459));
        return false;
    }

    JNINativeMethod natives[] = {
        {const_cast<char*>(JniS(kJ_0182)), const_cast<char*>(kUpReadDesc),
         reinterpret_cast<void*>(&Native_UplinkChannelRead)},
    };
    if (env->RegisterNatives(defined, natives, 1) != 0) {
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

    g_up.klass = static_cast<jclass>(env->NewGlobalRef(defined));
    g_up.ctor = ctor;
    g_up.internalName = std::move(internal);
    g_up.dotName = std::move(dotted);
    env->DeleteLocalRef(defined);
    return true;
}

bool cacheUplinkRefs(JNIEnv* env, jobject mcLoader) {
    jclass bbCls = LoadClassInLoader(env, mcLoader, "io.netty.buffer.ByteBuf");
    if (!bbCls) {
        Dbg("Uplink: no ByteBuf");
        return false;
    }
    g_up.byteBufCls = static_cast<jclass>(env->NewGlobalRef(bbCls));
    g_up.bbGetByte = env->GetMethodID(bbCls, JniS(kJ_0083), JniS(kJ_0084));
    g_up.bbWriterIndex = env->GetMethodID(bbCls, JniS(kJ_0087), JniS(kJ_0081));
    g_up.bbReaderIndex = env->GetMethodID(bbCls, JniS(kJ_0487), JniS(kJ_0081));
    g_up.bbGetBytes = env->GetMethodID(bbCls, JniS(kJ_0488), JniS(kJ_0489));
    env->DeleteLocalRef(bbCls);
    if (!g_up.bbGetByte || !g_up.bbWriterIndex || !g_up.bbReaderIndex || !g_up.bbGetBytes) {
        LogAndClearException(env, JniS(kJ_0459));
        return false;
    }

    jclass unCls = LoadClassInLoader(env, mcLoader, "io.netty.buffer.Unpooled");
    if (!unCls) {
        Dbg("Uplink: no Unpooled");
        return false;
    }
    g_up.unpooledCls = static_cast<jclass>(env->NewGlobalRef(unCls));
    g_up.wrappedBufferMid = env->GetStaticMethodID(unCls, JniS(kJ_0240), JniS(kJ_0237));
    env->DeleteLocalRef(unCls);
    if (!g_up.wrappedBufferMid) {
        LogAndClearException(env, JniS(kJ_0461));
        return false;
    }

    jclass pipCls = LoadClassInLoader(env, mcLoader, "io.netty.channel.ChannelPipeline");
    if (!pipCls) {
        Dbg("Uplink: no ChannelPipeline");
        return false;
    }
    g_up.pipelineContextClassMid = env->GetMethodID(
        pipCls, JniS(kJ_0492), JniS(kJ_0493));
    env->DeleteLocalRef(pipCls);
    if (!g_up.pipelineContextClassMid) {
        LogAndClearException(env, JniS(kJ_0461));
        return false;
    }

    // 兜底通道：Agent 没在的话这套就不装，透明转发不受影响
    jclass upCls = LoadClassInLoader(env, mcLoader, "com.twinproxypatch.agent.ModUiUplink");
    if (upCls) {
        g_up.uplinkCls = static_cast<jclass>(env->NewGlobalRef(upCls));
        g_up.uplinkSend = env->GetStaticMethodID(upCls, JniS(kJ_0490), JniS(kJ_0495));
        g_up.uplinkSetNative = env->GetStaticMethodID(upCls, JniS(kJ_0494), JniS(kJ_0125));
        g_up.uplinkNoteSwallowed = env->GetStaticMethodID(upCls, JniS(kJ_0496), JniS(kJ_0011));
        if (!g_up.uplinkNoteSwallowed) {
            env->ExceptionClear();
            g_up.uplinkNoteSwallowed = nullptr;
        }
        if (!g_up.uplinkSetNative) {
            env->ExceptionClear();
            g_up.uplinkSetNative = nullptr;
        }
        env->DeleteLocalRef(upCls);
        if (!g_up.uplinkSend) {
            env->ExceptionClear();
            g_up.uplinkSend = nullptr;
        }
    } else {
        env->ExceptionClear();
        Dbg("Uplink: no ModUiUplink, transparent forward only");
    }
    return true;
}

} // namespace

bool UplinkHandler_AttachToChannel(JNIEnv* env, jobject channel) {
    if (!env || !channel)
        return false;
    std::lock_guard<std::mutex> lock(g_upMu);
    if (!g_up.parseReady() || !g_up.attachReady()) {
        // 复用 relay 的 netty 方法表（pipeline/addFirst/fireChannelRead/release）
        if (!g_relay.valid() && !InstallRelayHandler(env))
            return false;
        jobject mcLoader = GetMinecraftClassLoader(env, g_jvmti);
        if (!mcLoader)
            return false;
        bool ok = true;
        if (!g_up.attachReady())
            ok = defineUplinkClass(env, mcLoader);
        if (ok && !g_up.parseReady())
            ok = cacheUplinkRefs(env, mcLoader);
        env->DeleteGlobalRef(mcLoader);
        if (!ok)
            return false;
    }

    /* v1.3.6.8: 原来无条件用 g_relay.netty.pipelineMid（属于 ChannelHandlerContext 接口），
       拿 Channel 当接收者调用，JVM 直接抛
       IncompatibleClassChangeError: NioSocketChannel does not implement ChannelHandlerContext。
       按实参类型选对方法 ID，通道是 ctx 还是 channel 都能挂。 */
    jmethodID pipeMid = g_relay.netty.pipelineMid;
    if (g_relay.netty.channelCls && g_relay.netty.channelPipelineMid &&
        env->IsInstanceOf(channel, g_relay.netty.channelCls)) {
        pipeMid = g_relay.netty.channelPipelineMid;
    }
    if (!pipeMid) {
        LogText(logtext::LT_UPLINK_03);
        return false;
    }
    jobject pipeline = env->CallObjectMethod(channel, pipeMid);
    if (!pipeline || env->ExceptionCheck()) {
        LogAndClearException(env, JniS(kJ_0459));
        if (pipeline)
            env->DeleteLocalRef(pipeline);
        return false;
    }

    char nameBuf[96];
    std::snprintf(nameBuf, sizeof(nameBuf), "proxy_uplink_%s", g_up.dotName.c_str());
    jstring name = env->NewStringUTF(nameBuf);
    // 必须挂在 splitter 之后、decoder 之前：
    //   pipeline 顺序是 splitter -> decoder -> bside -> prepender -> encoder
    //   addFirst 会在 splitter 之前，那里拿到的是 TCP 原始字节流（粘包/半包），
    //   按"一个包"整段转出去就是垃圾。挂 addBefore("decoder") 拿到的才是拆好帧的单包。
    jobject handler = env->NewObject(g_up.klass, g_up.ctor);
    bool ok = false;
    if (handler && !env->ExceptionCheck()) {
        jstring base = env->NewStringUTF("decoder");
        env->CallObjectMethod(pipeline, g_relay.netty.addBeforeMid, base, name, handler);
        ok = !env->ExceptionCheck();
        if (!ok)
            env->ExceptionClear();
        env->DeleteLocalRef(base);
    } else {
        env->ExceptionClear();
    }
    if (ok && g_up.uplinkCls && g_up.uplinkSetNative) {
        env->CallStaticVoidMethod(g_up.uplinkCls, g_up.uplinkSetNative, static_cast<jboolean>(JNI_TRUE));
        if (env->ExceptionCheck())
            env->ExceptionClear();
    }
    LogText(ok ? logtext::LT_UPLINK_02 : logtext::LT_UPLINK_03);
    if (handler)
        env->DeleteLocalRef(handler);
    env->DeleteLocalRef(name);
    env->DeleteLocalRef(pipeline);
    return ok;
}
