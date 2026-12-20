#pragma once
// 规则引擎：配置解析 + 判定 + 动作执行（v1.1.6.7 归一）
#include "include/jni.h"
// TwinProxy DLL external packet-filter rules (v1.0.8.5)
//
// The DLL relay drops clientbound packets whose Java type name matches a
// "type_name" DROP rule loaded from the unified TwinProxy.json (policy section).
// This mirrors the Java-side PacketFilter rule engine (same file, policy.rules)
// so protocol tables are externalized for the DLL too: edit JSON, no DLL rebuild.
//
// v1.1.0.3: unified config %APPDATA%\TwinProxy\TwinProxy.json (fallback: cwd TwinProxy.json).
// Also reads netease.blockMagicPackets - a master switch that force-drops the
// built-in NetEase magic-packet blocklist (set_border_size/lerp/leap,
// remove_mob_effect) regardless of policy rules.
//
// Config lookup order:
//   1) env TWINPROXY_POLICY_FILE
//   2) %APPDATA%\TwinProxy\TwinProxy.json
//   3) cwd TwinProxy.json
// If no file exists or it fails to parse, built-in defaults are used:
//   drop set_border_size / set_border_leap_size / remove_mob_effect (type_name).
// "packet_id" conditions are NOT evaluated by the DLL (no ID at object level);
// they are logged once so the user knows they belong to the Java side.

#include <string>
#include <string_view>
#include <vector>

namespace policy_rules {

// A single DROP rule's type-name condition values.
struct DropRule {
    std::string name;
    int priority = 0;
    std::vector<std::string> typeNames;  // conditions with type=="type_name"
};

// v1.1.1.2: 规则动作结果,DLL 侧与 Java 端 PacketFilterAction 同步
enum class Outcome { Drop, Rewrite, Pass };

// Returns true if a packet with this Java type name must be dropped.
// Thread-safe; lazily loads config on first call, then hot-reloads by mtime
// every ~1024 packets (file I/O kept off the hot path).
bool ShouldDrop(const std::string& typeName);

// v1.1.1.2: 完整动作评估,priority 降序首中即止（与 Java 端一致）：
//   命中 action=drop 规则 → Drop；action=rewrite 规则 → Rewrite；未命中 → Pass。
//   netease.blockMagicPackets 内置黑名单仍强制 Drop（与 Java 端 NeteaseConfig 一致）。
Outcome Evaluate(const std::string& typeName);

// Load (or reload) rules from the resolved config path. Returns count loaded.
// Exposed for tests / explicit reload.
int ReloadRules();

// Path resolution (order above). Exposed for tests.
std::string ResolvePolicyPath();

// ---------------------------------------------------------------- v1.1.6.7
bool ApplyToPacket(JNIEnv* env, jobject& packet, const std::string& typeName,
                   jclass noopCls, jmethodID noopMakeMid);

} // namespace policy_rules

// ---------------------------------------------------------------- v1.1.6.7
// 包分类（原 native/packet_policy.h 并入，命名空间名不变，调用点零改动）：
// 谁家的包、什么阶段放行。纯 inline，无实现文件。
// The remote connection belongs to A. Keep its heartbeat and mod handshake on A,
// while B supplies gameplay input after initialization has completed.
//
// 1.21.8: KeepAlive and CustomPayload moved from protocol.game to protocol.common.
namespace packet_policy {
inline constexpr std::string_view gamePrefix = "net.minecraft.network.protocol.game.";
inline constexpr std::string_view commonPrefix = "net.minecraft.network.protocol.common.";

inline bool isGamePacket(std::string_view name) {
    return name.substr(0, gamePrefix.size()) == gamePrefix;
}

inline bool isCommonPacket(std::string_view name) {
    return name.substr(0, commonPrefix.size()) == commonPrefix;
}

inline bool isOwnedByA(std::string_view name) {
    return name == "net.minecraft.network.protocol.common.ServerboundKeepAlivePacket" ||
           name == "net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket";
}

inline bool allowFromA(std::string_view name, bool bActive) {
    return !bActive || !isGamePacket(name) || isOwnedByA(name);
}

inline bool allowFromB(std::string_view name) {
    return isGamePacket(name) && !isOwnedByA(name);
}

// What B may receive. Gameplay packets always; common.* (keepalive, keepalive
// responses are handled by A's own connection) only once B is in PLAY.
inline bool isSessionPacket(std::string_view name, bool bPlayReady) {
    return isGamePacket(name) || (bPlayReady && isCommonPacket(name));
}
} // namespace packet_policy
