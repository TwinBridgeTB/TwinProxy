#include "proxy.h"
#include "../jni/jni_strings.h"
#include "jni/jni_strings.h"
#include "logging/log_texts.h"
#include "jvm/jvm_api.h"
#include "world/world_api.h"

// status_response.cpp — STATUS 应答构造（v1.2.7.7 从 world.cpp 拆出）
namespace {
std::u16string displayLine(const std::u16string& text, int maxWidth) {
    std::u16string out;
    int width = 0;
    for (size_t i = 0; i < text.size(); ++i) {
        char16_t c = text[i];
        if (c == u'\u00a7') { if (i + 1 < text.size()) ++i; continue; }
        if (c < 0x20 || c == 0x7f || c == u'\u2028' || c == u'\u2029') c = u' ';
        const bool pair = c >= 0xd800 && c <= 0xdbff && i + 1 < text.size()
            && text[i + 1] >= 0xdc00 && text[i + 1] <= 0xdfff;
        if (!pair && c >= 0xd800 && c <= 0xdfff) continue;
        // Conservative default-font widths keep both MOTD lines inside the list row.
        int advance = c == u' ' ? 4 : (c < 0x80 ? 6 : 9);
        if (width + advance > maxWidth - 9) { out += u'\u2026'; break; }
        out += c;
        if (pair) out += text[++i];
        width += advance;
    }
    return out;
}
}

std::u16string FormatServerMotd(const std::u16string& serverName,
                               const std::u16string& serverAddress) {
    std::u16string title = displayLine(serverName.empty() ? serverAddress : serverName, 135);
    if (title.empty()) title = u"\u5f85\u8fde\u63a5";
    std::u16string detail = serverAddress.empty()
        ? u"\u7b49\u5f85 A \u8fde\u63a5\u670d\u52a1\u5668"
        : displayLine(serverAddress, 240);
    return u"\u00a7d\u00a7lTwinProxy \u00a7r\u00a78\u2192 \u00a7f" + title
        + u"\n\u00a77" + detail + u"\u00a7r";
}

jobject BuildStatusResponse(JNIEnv* env, jobject mcLoader, const std::u16string& motdText) {
    if (env->PushLocalFrame(32) != JNI_OK) {
        LogText(logtext::LT_STATUS_04);
        env->ExceptionDescribe();
        env->ExceptionClear();
        return nullptr;
    }
    const char* step = "loading status classes";
    auto load = [&](const char* name) {
        step = name;
        return LoadClassInLoader(env, mcLoader, name);
    };
    auto build = [&]() -> jobject {
        jclass component = load("net.minecraft.network.chat.Component");
        if (!component) return nullptr;
        jclass version = load("net.minecraft.network.protocol.status.ServerStatus$Version");
        if (!version) return nullptr;
        jclass players = load("net.minecraft.network.protocol.status.ServerStatus$Players");
        if (!players) return nullptr;
        jclass serverStatus = load("net.minecraft.network.protocol.status.ServerStatus");
        if (!serverStatus) return nullptr;
        jclass packetClass = load("net.minecraft.network.protocol.status.ClientboundStatusResponsePacket");
        if (!packetClass) return nullptr;
        step = "java.util.Optional";
        jclass optional = env->FindClass("java/util/Optional");
        if (!optional) return nullptr;
        step = "java.util.Collections";
        jclass collections = env->FindClass("java/util/Collections");
        if (!collections) return nullptr;

        step = "Component.literal(String)";
        jmethodID literal = env->GetStaticMethodID(component, JniS(kJ_0245),
            JniS(kJ_0246));
        if (!literal) {
            env->ExceptionClear();
            literal = env->GetStaticMethodID(component, JniS(kJ_0247),
                JniS(kJ_0246));
        }
        if (!literal) return nullptr;
        // JNI initializes Version; JVMTI enumeration can return CLASS_NOT_PREPARED.
        step = "ServerStatus.Version.current()";
        jmethodID currentVersion = env->GetStaticMethodID(version, JniS(kJ_0248),
            JniS(kJ_0249));
        if (!currentVersion) {
            env->ExceptionClear();
            currentVersion = env->GetStaticMethodID(version, JniS(kJ_0250),
                JniS(kJ_0249));
        }
        if (!currentVersion) return nullptr;
        // v1.2.7.7: STATUS 必须按 A 端真实版本(1.21.8/772)回报。
        // 原来用 Version.current() 报的是 B 自己的 1.21.11，ViaFabricPlus 一看版本相同
        // 就完全不接管，B 端拿 139 项原生表硬解 A 端 1.21.8 包体，第一帧就错位断线。
        // 报 772 后 Via 才会挂上 1.21.8→1.21.11 的降级管线。
        step = "ServerStatus.Version(String,int)";
        jmethodID versionCtor = env->GetMethodID(version, JniS(kJ_0007), JniS(kJ_0115));
        if (env->ExceptionCheck()) env->ExceptionClear();
        step = "reading Minecraft version";
        step = "ServerStatus.Players(int,int,List)";
        jmethodID playersCtor = env->GetMethodID(players, JniS(kJ_0007), JniS(kJ_0251));
        if (!playersCtor) return nullptr;
        step = "Collections.emptyList()";
        jmethodID emptyList = env->GetStaticMethodID(collections, JniS(kJ_0017), JniS(kJ_0018));
        if (!emptyList) return nullptr;
        step = "Optional.of(Object)";
        jmethodID of = env->GetStaticMethodID(optional, JniS(kJ_0252), JniS(kJ_0253));
        if (!of) return nullptr;
        step = "Optional.empty()";
        jmethodID empty = env->GetStaticMethodID(optional, JniS(kJ_0254), JniS(kJ_0255));
        if (!empty) return nullptr;
        step = "ServerStatus constructor (vanilla or Forge)";
        bool forgeStatus = false;
        jmethodID statusCtor = env->GetMethodID(serverStatus, JniS(kJ_0007),
            JniS(kJ_0256));
        if (!statusCtor) {
            env->ExceptionClear();
            // Forge 1.20.1 adds an optional ServerStatusPing to the record.
            statusCtor = env->GetMethodID(serverStatus, JniS(kJ_0007),
                JniS(kJ_0257));
            forgeStatus = true;
        }
        if (!statusCtor) return nullptr;
        step = "ClientboundStatusResponsePacket(ServerStatus)";
        jmethodID packetCtor = env->GetMethodID(packetClass, JniS(kJ_0007),
            JniS(kJ_0258));
        if (!packetCtor) return nullptr;

        step = "MOTD string";
        jstring text = env->NewString(reinterpret_cast<const jchar*>(motdText.data()),
            static_cast<jsize>(motdText.size()));
        if (!text) return nullptr;
        step = "creating MOTD component";
        jobject motd = env->CallStaticObjectMethod(component, literal, text);
        if (env->ExceptionCheck() || !motd) return nullptr;
        step = "reading Minecraft version";
        jobject ver = nullptr;
        if (versionCtor) {
            jstring neteaseVer = env->NewStringUTF("1.21.8");
            if (neteaseVer) ver = env->NewObject(version, versionCtor, neteaseVer, (jint)772);
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
        if (!ver) ver = env->CallStaticObjectMethod(version, currentVersion);
        if (env->ExceptionCheck() || !ver) return nullptr;
        step = "wrapping Minecraft version";
        jobject verOpt = env->CallStaticObjectMethod(optional, of, ver);
        if (env->ExceptionCheck() || !verOpt) return nullptr;
        step = "creating player sample";
        jobject list = env->CallStaticObjectMethod(collections, emptyList);
        if (env->ExceptionCheck() || !list) return nullptr;
        step = "creating player counts";
        jobject slots = env->NewObject(players, playersCtor, (jint)1, (jint)0, list);
        if (env->ExceptionCheck() || !slots) return nullptr;
        step = "wrapping player counts";
        jobject slotsOpt = env->CallStaticObjectMethod(optional, of, slots);
        if (env->ExceptionCheck() || !slotsOpt) return nullptr;
        step = "creating empty optional";
        jobject absent = env->CallStaticObjectMethod(optional, empty);
        if (env->ExceptionCheck() || !absent) return nullptr;
        step = "creating ServerStatus";
        jobject status = forgeStatus
            ? env->NewObject(serverStatus, statusCtor, motd, slotsOpt, verOpt, absent, (jboolean)JNI_FALSE, absent)
            : env->NewObject(serverStatus, statusCtor, motd, slotsOpt, verOpt, absent, (jboolean)JNI_FALSE);
        if (env->ExceptionCheck() || !status) return nullptr;
        step = "creating ClientboundStatusResponsePacket";
        jobject packet = env->NewObject(packetClass, packetCtor, status);
        if (env->ExceptionCheck() || !packet) return nullptr;
        LogText(logtext::LT_STATUS_05, forgeStatus ? "Forge" : "vanilla");
        return packet;
    };
    jobject result = build();
    if (!result || env->ExceptionCheck()) {
        LogText(logtext::LT_STATUS_06, step);
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
        }
        result = nullptr;
    }
    return env->PopLocalFrame(result);
}