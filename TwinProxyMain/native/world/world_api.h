#pragma once
// 本目录聚合头：由 world/world_snapshot.h、world/status_response.h、world/snapshot_jni.h 合并而成。合并边界见下方 [merged] 注释。
#include "proxy.h"
#include <vector>

using SnapshotBoundary = bool (*)(JNIEnv*);

bool InstallWorldSnapshot(JNIEnv* env, jobject loader);
// Returned packets are global references, owned by the caller.
bool CaptureWorldSnapshot(JNIEnv* env, jobject minecraft, jobject connection,
                          SnapshotBoundary boundary, std::vector<jobject>& packets);
bool WriteSnapshotPacket(JNIEnv* env, jobject channel, jobject packet);
// v1.1.7.6: 772 clientbound position 原始写包（B 收到后才回 AcceptTeleportation）
// v1.3.1.13: wafMid 由调用方传入（refs 里从 io.netty.channel.Channel 接口解析的
// writeAndFlush(Object)ChannelFuture），不再每次 GetObjectClass 现场查——现场查在
// NioSocketChannel 上拿到 null 时会静默跳过，日志却照打"已写入"。
bool WritePositionPacketRaw(JNIEnv* env, jobject channel, jdouble x, jdouble y, jdouble z,
                            jfloat yaw, jfloat pitch, jint teleportId, jmethodID wafMid);
// v1.1.8.0: 772 game_state_change(reason=13 level_chunks_load_start) 原始写包（关闭 B 的"加载地形中"）
bool WriteLevelChunksLoadStartRaw(JNIEnv* env, jobject channel, jmethodID wafMid);
void WorldStoreLastPlayerPos(jdouble x, jdouble y, jdouble z, jfloat yaw, jfloat pitch);
void WorldGetLastPlayerPos(jdouble* x, jdouble* y, jdouble* z, jfloat* yaw, jfloat* pitch);

// ---- [merged] status_response.h ----
#include "include/jni.h"
#include <string>

std::u16string FormatServerMotd(const std::u16string& serverName,
                               const std::u16string& serverAddress);

// Returns a local packet reference, or nullptr with a diagnostic and no pending exception.
jobject BuildStatusResponse(JNIEnv* env, jobject mcLoader, const std::u16string& motd);

// ---- [merged] snapshot_jni.h ----
#include "jvm/jvm_api.h"
#include <stdexcept>
#include <unordered_map>

// Lookup caches live for one snapshot. Global class refs survive per-item local frames.
class SnapshotJni {
public:
    SnapshotJni(JNIEnv* env, jobject loader) : env(env), loader_(loader) {}
    ~SnapshotJni() { for (auto& entry : classes_) env->DeleteGlobalRef(entry.second); }
    SnapshotJni(const SnapshotJni&) = delete;
    SnapshotJni& operator=(const SnapshotJni&) = delete;

    void check() { if (env->ExceptionCheck()) throw std::runtime_error("JNI snapshot operation failed"); }
    jobject required(jobject object) {
        check();
        if (!object) throw std::runtime_error("Required snapshot object is missing");
        return object;
    }
    jclass type(const char* name) {
        auto it = classes_.find(name);
        if (it != classes_.end()) return it->second;
        jclass local = LoadClassInLoader(env, loader_, name);
        required(local);
        auto global = static_cast<jclass>(env->NewGlobalRef(local));
        env->DeleteLocalRef(local);
        required(global);
        classes_.emplace(name, global);
        return global;
    }
    jmethodID method(const char* owner, const char* name, const char* mapped,
                     const char* desc, bool isStatic = false) {
        std::string key = std::string(owner) + ":" + name + desc + (isStatic ? ":S" : "");
        auto it = methods_.find(key);
        if (it != methods_.end()) return it->second;
        jmethodID result = FindMappedMethod(env, type(owner), name, mapped, desc, isStatic);
        check();
        if (!result) throw std::runtime_error("Snapshot method missing: " + key);
        methods_.emplace(key, result);
        return result;
    }
    jfieldID field(const char* owner, const char* name, const char* mapped, const char* desc) {
        jclass cls = type(owner);
        jfieldID result = env->GetFieldID(cls, name, desc);
        if (!result && env->ExceptionCheck()) {
            jthrowable error = env->ExceptionOccurred();
            env->ExceptionClear();
            bool missing = env->IsInstanceOf(error, type("java.lang.NoSuchFieldError"));
            if (missing) result = env->GetFieldID(cls, mapped, desc);
            else env->Throw(error);
            env->DeleteLocalRef(error);
        }
        check();
        if (!result) throw std::runtime_error(std::string("Snapshot field missing: ") + owner + "." + name);
        return result;
    }
    template<class... Args> jobject object(jobject target, const char* owner, const char* name,
                                           const char* mapped, const char* desc, Args... args) {
        required(target);
        auto id = method(owner, name, mapped, desc);
        jobject result = env->CallObjectMethod(target, id, args...);
        check();
        return result;
    }
    template<class... Args> jobject stat(const char* owner, const char* name, const char* mapped,
                                         const char* desc, Args... args) {
        auto id = method(owner, name, mapped, desc, true);
        jobject result = env->CallStaticObjectMethod(type(owner), id, args...);
        check();
        return result;
    }
    template<class... Args> jobject make(const char* owner, const char* desc, Args... args) {
        auto ctor = method(owner, "<init>", "<init>", desc);
        return required(env->NewObject(type(owner), ctor, args...));
    }
    jobject get(jobject target, const char* owner, const char* name, const char* mapped, const char* desc) {
        required(target);
        auto id = field(owner, name, mapped, desc);
        jobject result = env->GetObjectField(target, id);
        check();
        return result;
    }
    jint getInt(jobject target, const char* owner, const char* name, const char* mapped) {
        required(target);
        auto id = field(owner, name, mapped, "I");
        jint result = env->GetIntField(target, id);
        check();
        return result;
    }
    // v1.3.1.19: 跳过构造函数分配对象（JNI 版 Unsafe.allocateInstance，不碰 sun.misc）。
    // 实例字段全是默认值（null/0），由调用方反射填。用于绕开网易魔改的会卡死的 ctor。
    jobject alloc(const char* owner) {
        return required(env->AllocObject(type(owner)));
    }
    // v1.3.1.19: 按字段描述符找实例字段，避开 named/SRG/obf 三种命名差异。
    // 遍历 getDeclaredFields() 逐个试 GetFieldID，命中描述符即返回，结果缓存。
    jfieldID fieldByType(const char* owner, const char* fieldDesc) {
        std::string key = std::string(owner) + "#" + fieldDesc;
        auto it = fieldsByType_.find(key);
        if (it != fieldsByType_.end()) return it->second;
        jclass cls = type(owner);
        jclass classCls = env->GetObjectClass(cls);
        jmethodID getFields = env->GetMethodID(classCls, "getDeclaredFields", "()[Ljava/lang/reflect/Field;");
        env->DeleteLocalRef(classCls);
        if (!getFields) {
            env->ExceptionClear();
            throw std::runtime_error(std::string("Snapshot no getDeclaredFields: ") + owner);
        }
        jobject arr = env->CallObjectMethod(cls, getFields);
        check();
        jfieldID found = nullptr;
        jsize n = env->GetArrayLength(static_cast<jarray>(arr));
        for (jsize i = 0; i < n && !found; ++i) {
            jobject f = env->GetObjectArrayElement(static_cast<jobjectArray>(arr), i);
            jclass fCls = env->GetObjectClass(f);
            jmethodID getName = env->GetMethodID(fCls, "getName", "()Ljava/lang/String;");
            jstring nm = getName ? static_cast<jstring>(env->CallObjectMethod(f, getName)) : nullptr;
            env->DeleteLocalRef(fCls);
            if (nm) {
                const char* cn = env->GetStringUTFChars(nm, nullptr);
                if (cn) {
                    jfieldID id = env->GetFieldID(cls, cn, fieldDesc);
                    if (env->ExceptionCheck()) env->ExceptionClear();
                    if (id) found = id;
                    env->ReleaseStringUTFChars(nm, cn);
                }
                env->DeleteLocalRef(nm);
            }
            env->DeleteLocalRef(f);
        }
        env->DeleteLocalRef(arr);
        if (!found) throw std::runtime_error(std::string("Snapshot field by type missing: ") + owner + " " + fieldDesc);
        fieldsByType_.emplace(key, found);
        return found;
    }
    void setObject(jobject target, jfieldID id, jobject value) {
        required(target);
        env->SetObjectField(target, id, value);
        check();
    }
#define SNAPSHOT_SCALAR(NAME, TYPE, JNI_CALL) \
    template<class... Args> TYPE NAME(jobject target, const char* owner, const char* name, \
                                     const char* mapped, const char* desc, Args... args) { \
        required(target); \
        auto id = method(owner, name, mapped, desc); \
        TYPE result = env->JNI_CALL(target, id, args...); \
        check(); \
        return result; \
    }
    SNAPSHOT_SCALAR(integer, jint, CallIntMethod)
    SNAPSHOT_SCALAR(real, jdouble, CallDoubleMethod)
    SNAPSHOT_SCALAR(decimal, jfloat, CallFloatMethod)
    SNAPSHOT_SCALAR(longValue, jlong, CallLongMethod)
    SNAPSHOT_SCALAR(boolean, jboolean, CallBooleanMethod)
#undef SNAPSHOT_SCALAR
    JNIEnv* env;
private:
    jobject loader_;
    std::unordered_map<std::string, jclass> classes_;
    std::unordered_map<std::string, jmethodID> methods_;
    std::unordered_map<std::string, jfieldID> fieldsByType_;
};

class SnapshotLocalFrame {
public:
    explicit SnapshotLocalFrame(JNIEnv* env) : env_(env) {
        if (env_->PushLocalFrame(128) != JNI_OK) throw std::runtime_error("Snapshot local frame allocation failed");
    }
    ~SnapshotLocalFrame() { env_->PopLocalFrame(nullptr); }
private:
    JNIEnv* env_;
};
