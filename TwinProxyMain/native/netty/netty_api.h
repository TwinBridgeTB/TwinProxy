#pragma once
// 本目录聚合头：由 netty/connection_hook.h、netty/relay_handler.h 合并而成。合并边界见下方 [merged] 注释。
#include "proxy.h"

bool InstallConnectionHook(JNIEnv* env);
bool UninstallConnectionHook(JNIEnv* env);

// ---- [merged] relay_handler.h ----

#include <string>

struct RelayHandler {
    jclass    klass  = nullptr;
    jmethodID ctor   = nullptr;
    std::string internalName;
    std::string dotName;

    struct NettyRefs {
        jclass    contextCls           = nullptr;
        jmethodID pipelineMid          = nullptr;
        // v1.3.6.8: Channel 自己也有 pipeline()，描述符一样但方法 ID 属于不同接口。
        // 拿 contextCls 的 ID 去调 NioSocketChannel 会抛 IncompatibleClassChangeError。
        jclass    channelCls           = nullptr;
        jmethodID channelPipelineMid   = nullptr;
        jmethodID fireChannelReadMid   = nullptr;
        jmethodID ctxWriteMid          = nullptr;
        jmethodID ctxWriteFlushMid     = nullptr;

        jclass    pipelineCls          = nullptr;
        jmethodID addFirstMid          = nullptr;
        jmethodID addBeforeMid         = nullptr;

        jclass    promiseCls           = nullptr;
        jmethodID promiseSetSuccessMid = nullptr;

        // v1.1.9.0: 丢包路径必须自己释放 msg，否则 ByteBuf 泄漏
        // v1.1.9.8: netty 4.x 的 release(Object) 返回 boolean，签名是 (Object)Z 不是 (Object)V
        jclass    referenceCountUtilCls = nullptr;
        jmethodID releaseMid            = nullptr;
        bool      releaseReturnsBool    = false;
    } netty;

    bool valid() const { return klass != nullptr; }
};

extern RelayHandler g_relay;

bool InstallRelayHandler(JNIEnv* env);

void RelayHandler_AttachToPipeline(JNIEnv* env, jobject ctx);

bool RelayHandler_AttachToPipelineObject(JNIEnv* env, jobject pipeline);

// B->A 的 MODUI 上行：在 B 的 pipeline 最前挂一个字节层 handler
bool UplinkHandler_AttachToChannel(JNIEnv* env, jobject channel);

void RelayFilter_MarkBypass(JNIEnv* env, jobject packet);
bool RelayHandler_DetachAll(JNIEnv* env);
