// dump.cpp , A 端方块注册表导出（诊断工具）

#include "proxy.h"
#include "../jni/jni_strings.h"
#include "jvm/jvm_api.h"
#include "logging/log_texts.h"

#include <windows.h>
#include <cstdio>
#include <cstring>
#include <string>

extern bool GetProjectRoot(char* out, size_t cap);

namespace {

constexpr int kCustomMin = 27946;   // 与 ChunkIdRemap.CUSTOM_MIN 保持一致
constexpr int kMaxStates = 200000;  // 防御：注册表异常时不要跑飞

std::string JStrTake(JNIEnv* env, jstring js) {
    if (!js) return std::string();
    const char* c = env->GetStringUTFChars(js, nullptr);
    std::string s = c ? c : "";
    if (c) env->ReleaseStringUTFChars(js, c);
    env->DeleteLocalRef(js);
    return s;
}

std::string EscapeJson(const std::string& in) {
    std::string out;
    out.reserve(in.size() + 8);
    for (char ch : in) {
        unsigned char c = (unsigned char)ch;
        switch (c) {
            case '"':  out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n";  break;
            case '\r': out += "\\r";  break;
            case '\t': out += "\\t";  break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += (char)c;
                }
        }
    }
    return out;
}

// GetMethodID / GetStaticFieldID 失败时会留下 pending exception，
// 不清理的话后面所有 JNI 调用都在异常态下执行（未定义行为）。
jmethodID Mid(JNIEnv* env, jclass c, const char* name, const char* sig) {
    if (!c) return nullptr;
    jmethodID m = env->GetMethodID(c, name, sig);
    if (!m) { if (env->ExceptionCheck()) env->ExceptionClear(); }
    return m;
}

jfieldID Sid(JNIEnv* env, jclass c, const char* name, const char* sig) {
    if (!c) return nullptr;
    jfieldID f = env->GetStaticFieldID(c, name, sig);
    if (!f) { if (env->ExceptionCheck()) env->ExceptionClear(); }
    return f;
}

// 先走 MC classloader；拿不到时退回 FindClass（少数注入时机下 system loader 也能命中）
jclass LoadMc(JNIEnv* env, jobject mcLoader, const char* dotName, const char* slashName) {
    jclass c = nullptr;
    if (mcLoader) {
        c = LoadClassInLoader(env, mcLoader, dotName);
        if (!c && env->ExceptionCheck()) env->ExceptionClear();
    }
    if (!c) {
        c = env->FindClass(slashName);
        if (!c && env->ExceptionCheck()) env->ExceptionClear();
    }
    return c;
}

bool WriteFileUtf8(const char* path, const std::string& text) {
    FILE* f = nullptr;
    if (fopen_s(&f, path, "wb") != 0 || !f) return false;
    size_t n = fwrite(text.data(), 1, text.size(), f);
    fclose(f);
    return n == text.size();
}

// 取一个 BlockState 的 "namespace:path"（先走 Registry.getKey，失败则空）
std::string BlockKeyOf(JNIEnv* env, jobject state, jmethodID getBlockM,
                       jobject blockRegistry, jmethodID getKeyM, bool keyIsResourceKey,
                       int& noBlock, int& noKey) {
    if (!getBlockM || !blockRegistry || !getKeyM) { ++noKey; return std::string(); }

    jobject block = env->CallObjectMethod(state, getBlockM);
    if (env->ExceptionCheck()) { env->ExceptionClear(); ++noBlock; return std::string(); }
    if (!block) { ++noBlock; return std::string(); }

    jobject rl = env->CallObjectMethod(blockRegistry, getKeyM, block);
    if (env->ExceptionCheck()) { env->ExceptionClear(); env->DeleteLocalRef(block); ++noKey; return std::string(); }
    env->DeleteLocalRef(block);
    if (!rl) { ++noKey; return std::string(); }

    jclass rlCls = env->GetObjectClass(rl);

    // ResourceKey → ResourceLocation
    jobject loc = rl;
    if (keyIsResourceKey) {
        jmethodID locM = Mid(env, rlCls, JniS(kJ_0183),
                             JniS(kJ_0154));
        if (locM) {
            jobject l2 = env->CallObjectMethod(rl, locM);
            if (env->ExceptionCheck()) env->ExceptionClear();
            else if (l2) loc = l2;
        }
    }

    jclass locCls = (loc == rl) ? rlCls : env->GetObjectClass(loc);
    jmethodID toStr = Mid(env, locCls, JniS(kJ_0127), JniS(kJ_0055));
    std::string s;
    if (toStr) {
        s = JStrTake(env, (jstring)env->CallObjectMethod(loc, toStr));
        if (env->ExceptionCheck()) { env->ExceptionClear(); s.clear(); }
    }
    if (s.empty()) ++noKey;

    if (locCls != rlCls) env->DeleteLocalRef(locCls);
    if (loc != rl) env->DeleteLocalRef(loc);
    env->DeleteLocalRef(rlCls);
    env->DeleteLocalRef(rl);
    return s;
}

// v1.2.0.5：从 BlockState.toString() 里抠方块名兜底。
std::string ExtractBlockKeyFromDesc(const std::string& desc) {
    size_t p = desc.find("Block{");
    if (p == std::string::npos) return std::string();
    p += 6;
    size_t e = desc.find('}', p);
    if (e == std::string::npos || e <= p) return std::string();
    return desc.substr(p, e - p);
}

} // namespace

// v1.2.0.4：classloader 缓存。
static jobject s_dumpLoaderGlobal = nullptr;

static jobject DumpLoader(JNIEnv* env) {
    if (!s_dumpLoaderGlobal) {
        // GetMinecraftClassLoader 内部已经 NewGlobalRef 并返回全局引用，
        // 这里直接保存，不再套一层 NewGlobalRef（否则每轮多泄漏一个 global ref）。
        jobject l = GetMinecraftClassLoader(env, g_jvmti);
        if (l) s_dumpLoaderGlobal = l;
        if (!s_dumpLoaderGlobal) return nullptr;
    }
    return env->NewLocalRef(s_dumpLoaderGlobal);
}

// 返回 true 表示成功写出文件（细节走日志 LT_BLOCKDUMP_01/02）
bool Dump_BlockRegistry(JNIEnv* env) {
    if (!env) return false;
    LogText(logtext::LT_BLOCKDUMP_03);

    std::string out;
    const char* stage = "init";
    int total = -1, emitted = 0, nullStates = 0, noBlock = 0, noKey = 0;
    bool ok = false;

    // 1. 类加载器 + 四个类
    jobject mcLoader = DumpLoader(env);

    stage = "load_block_class";
    jclass blockCls = LoadMc(env, mcLoader, "net.minecraft.world.level.block.Block",
                             "net/minecraft/world/level/block/Block");
    jclass mapperCls = nullptr, builtinCls = nullptr, regCls = nullptr;

    if (blockCls) {
        // 2. BLOCK_STATE_REGISTRY
        stage = "block_state_registry";
        jfieldID regField = Sid(env, blockCls, JniS(kJ_0184),
                                JniS(kJ_0185));
        jobject registry = regField ? env->GetStaticObjectField(blockCls, regField) : nullptr;
        if (env->ExceptionCheck()) { env->ExceptionClear(); registry = nullptr; }

        if (!registry) {
            stage = "registry_null";
        } else {
            // 3. IdMapper.size() / byId(int)
            stage = "idmapper_methods";
            mapperCls = LoadMc(env, mcLoader, "net.minecraft.core.IdMapper",
                               "net/minecraft/core/IdMapper");
            jmethodID sizeM = Mid(env, mapperCls, JniS(kJ_0080), JniS(kJ_0081));
            jmethodID byIdM = Mid(env, mapperCls, JniS(kJ_0186), JniS(kJ_0082));

            // 4. BuiltInRegistries.BLOCK.getKey(Block) → ResourceLocation
            builtinCls = LoadMc(env, mcLoader, "net.minecraft.core.registries.BuiltInRegistries",
                                "net/minecraft/core/registries/BuiltInRegistries");
            regCls = LoadMc(env, mcLoader, "net.minecraft.core.Registry",
                            "net/minecraft/core/Registry");

            jobject blockRegistry = nullptr;
            jmethodID getKeyM = nullptr;
            bool keyIsResourceKey = false;
            jfieldID blockField = Sid(env, builtinCls, JniS(kJ_0187), JniS(kJ_0188));
            if (blockField) {
                blockRegistry = env->GetStaticObjectField(builtinCls, blockField);
                if (env->ExceptionCheck()) { env->ExceptionClear(); blockRegistry = nullptr; }
            }
            if (blockRegistry) {
                getKeyM = Mid(env, regCls, JniS(kJ_0132),
                              JniS(kJ_0189));
                if (!getKeyM) {
                    // 1.21.2 起返回 ResourceKey<T>，A 端（1.21.8）只能命中这一支
                    getKeyM = Mid(env, regCls, JniS(kJ_0132),
                                  JniS(kJ_0190));
                    if (getKeyM) keyIsResourceKey = true;
                }
            }

            if (sizeM && byIdM) {
                stage = "iterate";
                jint t = env->CallIntMethod(registry, sizeM);
                if (env->ExceptionCheck()) { env->ExceptionClear(); t = -1; }
                total = (int)t;

                if (total > 0 && total < kMaxStates) {
                    // v1.2.0.7：导出整张注册表。
                    const int effMin = 0;
                    jmethodID getBlockM = nullptr;   // 首次拿到 state 类后再取
                    jmethodID toStrM = nullptr;      // toString 同理，缓存一次
                    out.reserve(64 * 1024);

                    // v1.2.0.7：整表导出 + 分批执行。
                    constexpr jint kBatch = 256;
                    bool frameOpen = false;
                    for (jint id = effMin; id < total; ++id) {
                        if (!frameOpen && env->PushLocalFrame(512) == JNI_OK) frameOpen = true;

                        jobject st = env->CallObjectMethod(registry, byIdM, id);
                        if (env->ExceptionCheck()) {
                            env->ExceptionClear();
                            ++nullStates;
                        } else if (!st) {
                            ++nullStates;
                        } else {
                            jclass stCls = env->GetObjectClass(st);

                            if (!getBlockM) {
                                // getBlock() 定义在父类 BlockBehaviour$BlockStateBase，
                                // GetMethodID 会沿父类链查，正好省掉手动上溯。
                                getBlockM = Mid(env, stCls, JniS(kJ_0191),
                                                JniS(kJ_0192));
                                toStrM = Mid(env, stCls, JniS(kJ_0127), JniS(kJ_0055));
                            }

                            std::string desc;
                            if (toStrM) {
                                desc = JStrTake(env, (jstring)env->CallObjectMethod(st, toStrM));
                                if (env->ExceptionCheck()) { env->ExceptionClear(); desc.clear(); }
                            }

                            std::string key = BlockKeyOf(env, st, getBlockM, blockRegistry, getKeyM,
                                                         keyIsResourceKey, noBlock, noKey);

                            // v1.2.0.5：getKey/getBlock 的 methodID 只要有一个没拿到，
                            // 上面就返回空串。此时用 toString 里的名字兜底，
                            // 保证导出的表一定能用于 A_id → B_id 映射。
                            if (key.empty()) {
                                key = ExtractBlockKeyFromDesc(desc);
                                if (!key.empty()) --noKey;   // 已兜底成功，不算失败
                            }

                            // 不再用定长 buffer：带多属性的方块 state 文本可能几百字符，
                            // 512 字节的 snprintf 会截断成非法 JSON。
                            if (emitted) out += ',';
                            out += "{\"id\":";
                            out += std::to_string((int)id);
                            out += ",\"block\":\"";
                            out += EscapeJson(key);
                            out += "\",\"state\":\"";
                            out += EscapeJson(desc);
                            out += "\"}";
                            ++emitted;

                            // 每条用完立刻释放，不要攒到批末（全量 3 万条时
                            // 攒批会让局部引用表反复扩容）
                            env->DeleteLocalRef(stCls);
                            env->DeleteLocalRef(st);
                        }

                        if ((id % kBatch) == (kBatch - 1)) {
                            if (frameOpen) { env->PopLocalFrame(nullptr); frameOpen = false; }
                            Sleep(20);
                        }
                    }
                    if (frameOpen) { env->PopLocalFrame(nullptr); frameOpen = false; }

                    stage = "ok";
                } else {
                    stage = "bad_total";
                }
            } else {
                stage = "idmapper_methods_missing";
            }

            if (blockRegistry) env->DeleteLocalRef(blockRegistry);
            env->DeleteLocalRef(registry);
        }
    }

    if (regCls)     env->DeleteLocalRef(regCls);
    if (builtinCls) env->DeleteLocalRef(builtinCls);
    if (mapperCls)  env->DeleteLocalRef(mapperCls);
    if (blockCls)   env->DeleteLocalRef(blockCls);
    if (mcLoader)   env->DeleteLocalRef(mcLoader);

    // 5. 落盘（无论成败都写一份，失败时 stage 指明卡点）
    char root[MAX_PATH] = {0};
    char path[MAX_PATH * 2] = {0};
    if (GetProjectRoot(root, sizeof(root)))
        std::snprintf(path, sizeof(path), "%s\\logs\\block_registry_dump.json", root);

    const bool iterOk = (std::strcmp(stage, "ok") == 0);

    std::string body;
    body.reserve(out.size() + 512);
    body += "{\n  \"ok\": ";
    body += iterOk ? "true" : "false";
    body += ",\n  \"stage\": \"";
    body += stage;
    body += "\",\n  \"total\": " + std::to_string(total);
    body += ",\n  \"customMin\": " + std::to_string(kCustomMin);
    body += ",\n  \"emitted\": " + std::to_string(emitted);
    body += ",\n  \"nullStates\": " + std::to_string(nullStates);
    body += ",\n  \"noBlock\": " + std::to_string(noBlock);
    body += ",\n  \"noKey\": " + std::to_string(noKey);
    body += ",\n  \"entries\": [";
    body += out;
    body += "]\n}\n";

    ok = (path[0] != 0) && WriteFileUtf8(path, body);

    if (ok && iterOk)
        LogText(logtext::LT_BLOCKDUMP_01, emitted, total, path);
    else
        LogText(logtext::LT_BLOCKDUMP_02, ok ? stage : "write_file_failed");

    return ok;
}
