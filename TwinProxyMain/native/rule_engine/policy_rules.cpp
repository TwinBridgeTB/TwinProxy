#include "policy_rules.h"
#include "proxy.h"   // v1.1.1.3: GetRealRoamingAppData（固定读真实用户 Roaming）
#include "logging/log_texts.h"
#include "../jni/jni_strings.h"   // 异常上下文标签密文表

#include <windows.h>
#include <algorithm>
#include <atomic>
#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <mutex>
#include <sstream>
#include <utility>

namespace policy_rules {

// ============ minimal JSON parser (subsets only) ============
struct JsonValue {
    enum Type { Null, Bool, Num, Str, Arr, Obj };
    Type type = Null;
    bool b = false;
    double num = 0;
    std::string str;
    std::vector<JsonValue> arr;
    std::vector<std::pair<std::string, JsonValue>> obj;

    const JsonValue* find(const std::string& key) const {
        if (type != Obj) return nullptr;
        for (const auto& kv : obj)
            if (kv.first == key) return &kv.second;
        return nullptr;
    }
};

class JsonParser {
public:
    explicit JsonParser(const std::string& text) : s_(text) {}
    bool ok() const { return ok_; }
    JsonValue parse() {
        JsonValue v = parseValue();
        skipWs();
        if (pos_ != s_.size()) { ok_ = false; return JsonValue(); }
        return v;
    }

private:
    const std::string& s_;
    size_t pos_ = 0;
    bool ok_ = true;

    void skipWs() {
        while (pos_ < s_.size() && (s_[pos_] == ' ' || s_[pos_] == '\t' ||
               s_[pos_] == '\r' || s_[pos_] == '\n')) ++pos_;
    }

    JsonValue parseValue() {
        skipWs();
        if (pos_ >= s_.size()) { ok_ = false; return JsonValue(); }
        char c = s_[pos_];
        if (c == '{') return parseObj();
        if (c == '[') return parseArr();
        if (c == '"') return parseStr();
        if (c == 't' || c == 'f') return parseBool();
        // v1.1.8.7: null 分支原直接 pos_ += 4，不校验剩余长度,截断的配置会让
        // 游标越界后再被后续循环当"已到末尾"处理，解析结果变成半截对象。
        if (c == 'n') {
            if (s_.compare(pos_, 4, "null") != 0) { ok_ = false; return JsonValue(); }
            pos_ += 4;
            return JsonValue();
        }
        if (c == '-' || (c >= '0' && c <= '9')) return parseNum();
        ok_ = false;
        return JsonValue();
    }

    JsonValue parseObj() {
        JsonValue v; v.type = JsonValue::Obj;
        ++pos_;  // {
        skipWs();
        if (pos_ < s_.size() && s_[pos_] == '}') { ++pos_; return v; }
        while (pos_ < s_.size()) {
            skipWs();
            if (pos_ >= s_.size() || s_[pos_] != '"') { ok_ = false; break; }
            JsonValue key = parseStr();
            skipWs();
            if (pos_ >= s_.size() || s_[pos_] != ':') { ok_ = false; break; }
            ++pos_;  // :
            JsonValue val = parseValue();
            if (!ok_) break;
            v.obj.emplace_back(std::move(key.str), std::move(val));
            skipWs();
            if (pos_ < s_.size() && s_[pos_] == ',') { ++pos_; continue; }
            if (pos_ < s_.size() && s_[pos_] == '}') { ++pos_; break; }
            ok_ = false;
            break;
        }
        return v;
    }

    JsonValue parseArr() {
        JsonValue v; v.type = JsonValue::Arr;
        ++pos_;  // [
        skipWs();
        if (pos_ < s_.size() && s_[pos_] == ']') { ++pos_; return v; }
        while (pos_ < s_.size()) {
            JsonValue val = parseValue();
            if (!ok_) break;
            v.arr.push_back(std::move(val));
            skipWs();
            if (pos_ < s_.size() && s_[pos_] == ',') { ++pos_; continue; }
            if (pos_ < s_.size() && s_[pos_] == ']') { ++pos_; break; }
            ok_ = false;
            break;
        }
        return v;
    }

    JsonValue parseStr() {
        JsonValue v; v.type = JsonValue::Str;
        ++pos_;  // "
        std::string out;
        while (pos_ < s_.size()) {
            char c = s_[pos_++];
            if (c == '"') { v.str = std::move(out); return v; }
            if (c == '\\' && pos_ < s_.size()) {
                char e = s_[pos_++];
                switch (e) {
                    case '"': out += '"'; break;
                    case '\\': out += '\\'; break;
                    case '/': out += '/'; break;
                    case 'n': out += '\n'; break;
                    case 't': out += '\t'; break;
                    case 'r': out += '\r'; break;
                    default:
                        // \uXXXX: keep raw escaped form (not needed for our keys)
                        out += '\\'; out += e; break;
                }
                continue;
            }
            out += c;
        }
        ok_ = false;
        return v;
    }

    JsonValue parseNum() {
        JsonValue v; v.type = JsonValue::Num;
        size_t start = pos_;
        while (pos_ < s_.size() && (isdigit((unsigned char)s_[pos_]) ||
               s_[pos_] == '-' || s_[pos_] == '.' || s_[pos_] == 'e' || s_[pos_] == 'E' ||
               s_[pos_] == '+')) ++pos_;
        v.num = atof(s_.substr(start, pos_ - start).c_str());
        return v;
    }

    JsonValue parseBool() {
        JsonValue v; v.type = JsonValue::Bool;
        if (s_.compare(pos_, 4, "true") == 0) { v.b = true; pos_ += 4; return v; }
        if (s_.compare(pos_, 5, "false") == 0) { v.b = false; pos_ += 5; return v; }
        ok_ = false;
        return v;
    }
};

// ============ rule model ============
enum class Action { Drop, Pass, Rewrite };

struct Rule {
    std::string name;
    int priority = 0;
    Action action = Action::Pass;
    bool enabled = true;   // v1.0.8.5: Vape Value enabled 语义,规则可停用不删除
    std::vector<std::string> typeNames;
};

static std::string ToLower(std::string s) {
    for (auto& c : s) c = (char)tolower((unsigned char)c);
    return s;
}

static Action ParseAction(const std::string& a) {
    std::string s = ToLower(a);
    if (s == "drop") return Action::Drop;
    if (s == "rewrite") return Action::Rewrite;
    return Action::Pass;
}

// ============ built-in defaults (no config file) ============
static std::vector<Rule> DefaultRules() {
    std::vector<Rule> r;
    {
        Rule x; x.name = "set_border_size"; x.priority = 100; x.action = Action::Drop;
        x.typeNames.push_back("clientbound/minecraft:set_border_size");
        x.typeNames.push_back("net.minecraft.network.protocol.game.ClientboundSetBorderSizePacket");
        r.push_back(std::move(x));
    }
    {
        // v1.1.6.4: 补齐 set_border_lerp_size,Java PacketFilterRuleSet.defaults() 是 5 条、
        Rule x; x.name = "set_border_lerp_size"; x.priority = 95; x.action = Action::Drop;
        x.typeNames.push_back("clientbound/minecraft:set_border_lerp_size");
        x.typeNames.push_back("net.minecraft.network.protocol.game.ClientboundSetBorderLerpSizePacket");
        r.push_back(std::move(x));
    }
    {
        Rule x; x.name = "set_border_leap_size"; x.priority = 90; x.action = Action::Drop;
        x.typeNames.push_back("clientbound/minecraft:set_border_leap_size");
        r.push_back(std::move(x));
    }
    {
        Rule x; x.name = "remove_mob_effect"; x.priority = 80; x.action = Action::Drop;
        x.typeNames.push_back("clientbound/minecraft:remove_mob_effect");
        x.typeNames.push_back("net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket");
        r.push_back(std::move(x));
    }
    // v1.1.6.4: Java 侧第 5 条 remove_mob_effect_id71（packetId=76，priority 70）不在 DLL 复刻,
    // DLL 的 Evaluate() 只有 typeName 上下文，没有包 ID（见 policy_rules.h 末尾说明），
    // 按 ID 拦截的职责留在 Java DefaultStrategy。此处补齐 4 条 typeName 规则即可对齐语义。
    return r;
}

// ============ config path resolution ============
std::string ResolvePolicyPath() {
    // v1.1.0.3: 统一配置,%APPDATA%\TwinProxy\TwinProxy.json（顶层 policy 段，与 Java 端同一文件）
    const char* env = getenv("TWINPROXY_POLICY_FILE");
    if (env && *env) return env;
    // 2) 真实 Roaming\TwinProxy\TwinProxy.json（固定 C 盘）
    char roaming[MAX_PATH];
    if (GetRealRoamingAppData(roaming, sizeof(roaming))) {
        std::string p = std::string(roaming) + "\\TwinProxy\\TwinProxy.json";
        DWORD attr = GetFileAttributesA(p.c_str());
        if (attr != INVALID_FILE_ATTRIBUTES) return p;
    }
    // 3) 工作目录 TwinProxy.json
    DWORD attr = GetFileAttributesA("TwinProxy.json");
    if (attr != INVALID_FILE_ATTRIBUTES) return "TwinProxy.json";
    // no file -> empty means "use defaults"
    return "";
}

// ============ load rules from JSON text ============
static std::vector<Rule> ParseRulesJson(const std::string& text, int& outEnabled, bool& outOk,
                                        bool& outBlockMagic, std::vector<int>& outBlockPacketIds) {
    std::vector<Rule> rules;
    outEnabled = 1;
    outOk = true;
    outBlockMagic = true;  // 缺省屏蔽（与 Java NeteaseConfig.blockMagicPackets 默认一致）
    outBlockPacketIds.clear();
    JsonParser p(text);
    JsonValue root = p.parse();
    if (!p.ok()) { outOk = false; return rules; }
    // 网易魔改包屏蔽（不依赖 policy 段,独立总开关）
    const JsonValue* netease = root.find("netease");
    if (netease) {
        const JsonValue* bm = netease->find("blockMagicPackets");
        if (bm && bm->type == JsonValue::Bool) outBlockMagic = bm->b;
        const JsonValue* ids = netease->find("blockPacketIds");
        if (ids && ids->type == JsonValue::Arr) {
            for (const auto& iv : ids->arr)
                if (iv.type == JsonValue::Num) outBlockPacketIds.push_back((int)iv.num);
        }
    }
    const JsonValue* policy = root.find("policy");
    if (!policy) { outOk = false; return rules; }
    const JsonValue* enabled = policy->find("enabled");
    if (enabled && enabled->type == JsonValue::Bool) outEnabled = enabled->b ? 1 : 0;
    const JsonValue* rs = policy->find("rules");
    // v1.1.0.5: 兼容 Java PatchConfig 的对象格式 {"rules":[...]}（数组格式仍支持）
    if (rs && rs->type == JsonValue::Obj)
        rs = rs->find("rules");
    if (!rs || rs->type != JsonValue::Arr) { outOk = false; return rules; }
    for (const auto& rv : rs->arr) {
        if (rv.type != JsonValue::Obj) continue;
        Rule r;
        if (const JsonValue* n = rv.find("name")) r.name = n->str;
        if (const JsonValue* pr = rv.find("priority"))
            if (pr->type == JsonValue::Num) r.priority = (int)pr->num;
        if (const JsonValue* a = rv.find("action")) r.action = ParseAction(a->str);
        if (const JsonValue* e = rv.find("enabled"))
            if (e->type == JsonValue::Bool) r.enabled = e->b;   // 缺省 true，停用规则不删除
        const JsonValue* cs = rv.find("conditions");
        if (cs && cs->type == JsonValue::Arr) {
            bool skipRule = false;
            for (const auto& cv : cs->arr) {
                if (cv.type != JsonValue::Obj) continue;
                const JsonValue* t = cv.find("type");
                if (!t) continue;
                if (t->str == "packet_id") continue;        // packet_id ignored at DLL level
                // v1.2.7.3: 条件类型不认识（如 world_not_ready）→ 整条规则不参与 DLL 侧判定。
                // 否则只剩 type_name 条件生效，会把这包在 A 端无差别吞掉。
                if (t->str != "type_name") { skipRule = true; break; }
                const JsonValue* tn = cv.find("typeName");
                if (tn) r.typeNames.push_back(tn->str);
            }
            if (skipRule) continue;
        }
        if (!r.typeNames.empty()) rules.push_back(std::move(r));
    }
    // v1.0.8.7: 规则按 priority 降序排序,ShouldDrop 按数组顺序首中即止，
    // 此前只按 JSON 写入顺序遍历，priority 字段形同虚设（注释声称降序但未实现）。
    std::sort(rules.begin(), rules.end(), [](const Rule& a, const Rule& b) {
        return a.priority > b.priority;
    });
    return rules;
}

// ============ state & hot reload ============
struct State {
    std::mutex mtx;
    std::vector<Rule> rules;
    bool enabled = true;
    bool blockMagic = true;   // v1.1.0.3: 网易魔改包屏蔽（netease.blockMagicPackets）
    std::vector<int> blockPacketIds;   // v1.1.0.4: 用户自定义包 ID（netease.blockPacketIds，Java 端生效）
    std::string path;          // resolved policy path ("" = defaults)
    unsigned long long mtime = 0;
    unsigned long long size = 0;
    long long counter = 0;
    bool initialized = false;
    bool warnedPacketId = false;
};

static State& S() {
    static State s;
    return s;
}

static unsigned long long FileStamp(const std::string& path) {
    WIN32_FILE_ATTRIBUTE_DATA d;
    if (!GetFileAttributesExA(path.c_str(), GetFileExInfoStandard, &d))
        return 0;
    ULARGE_INTEGER t;
    t.HighPart = d.ftLastWriteTime.dwHighDateTime;
    t.LowPart = d.ftLastWriteTime.dwLowDateTime;
    return t.QuadPart ^ ((unsigned long long)d.nFileSizeLow << 1);
}

static void LoadInto(State& st) {
    std::string path = ResolvePolicyPath();
    st.path = path;
    if (path.empty()) {
        st.rules = DefaultRules();
        st.enabled = true;
        st.blockMagic = true;
        st.blockPacketIds.clear();
        st.mtime = 0;
        st.size = 0;
        return;
    }
    std::ifstream f(path, std::ios::binary);
    if (!f) {
        st.rules = DefaultRules();
        st.enabled = true;
        st.blockMagic = true;
        st.blockPacketIds.clear();
        return;
    }
    std::ostringstream ss;
    ss << f.rdbuf();
    int en = 1;
    bool ok = true;
    bool blockMagic = true;
    std::vector<int> blockPacketIds;   // v1.1.0.4: 用户自定义包 ID（netease.blockPacketIds）
    st.rules = ParseRulesJson(ss.str(), en, ok, blockMagic, blockPacketIds);
    st.blockMagic = blockMagic;
    st.blockPacketIds = blockPacketIds;
    if (!ok) {
        // v1.0.8.5: 文件存在但内容损坏/结构缺失 -> 回退内置默认，保持吞包行为不静默失效
        st.rules = DefaultRules();
        st.enabled = true;
    } else {
        st.enabled = en != 0;
    }
    st.mtime = FileStamp(path);
    st.size = (unsigned long long)ss.str().size();
    if (ss.str().find("\"type\": \"packet_id\"") != std::string::npos ||
        ss.str().find("\"type\":\"packet_id\"") != std::string::npos)
        st.warnedPacketId = true;
}

int ReloadRules() {
    State& st = S();
    std::lock_guard<std::mutex> l(st.mtx);
    LoadInto(st);
    return (int)st.rules.size();
}

// ============ NetEase magic-packet blocklist (v1.1.0.3) ============
// 网易魔改端存在、原版 B 端解码失败的包。与 Java PacketFilterRuleSet.defaults() 对齐。
// 用精确匹配：网易魔改可能改包名前缀，但类名/包名末尾稳定。
bool IsMagicPacket(const std::string& typeName) {
    static const char* kMagic[] = {
        // PacketType 名（Java 侧 typeName 条件同款）
        "clientbound/minecraft:set_border_size",
        "clientbound/minecraft:set_border_lerp_size",
        "clientbound/minecraft:set_border_leap_size",
        "clientbound/minecraft:remove_mob_effect",
        // 完整类名（DLL JniClassName 输出）
        "net.minecraft.network.protocol.game.ClientboundSetBorderSizePacket",
        "net.minecraft.network.protocol.game.ClientboundSetBorderLerpSizePacket",
        "net.minecraft.network.protocol.game.ClientboundSetBorderLeapSizePacket",
        "net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket",
    };
    for (const char* p : kMagic) {
        if (typeName == p) return true;
    }
    return false;
}

bool ShouldDrop(const std::string& typeName) {
    return Evaluate(typeName) == Outcome::Drop;
}

Outcome Evaluate(const std::string& typeName) {
    State& st = S();
    std::lock_guard<std::mutex> l(st.mtx);
    if (!st.initialized) {
        st.initialized = true;
        LoadInto(st);
    }
    // hot reload: check mtime every ~1024 packets
    long long n = ++st.counter;
    if ((n & 1023) == 0 && !st.path.empty()) {
        unsigned long long stamp = FileStamp(st.path);
        if (stamp != st.mtime) LoadInto(st);
    }
    // v1.1.0.3: 网易魔改包屏蔽总开关,内置黑名单强制丢弃（不依赖 rules/enabled；
    if (st.blockMagic && IsMagicPacket(typeName)) {
        return Outcome::Drop;
    }
    if (!st.enabled || st.rules.empty()) return Outcome::Pass;
    // priority descending; first enabled rule whose typeName matches decides
    // (v1.0.8.5: Vape Value enabled 语义,停用规则跳过)
    // v1.1.1.2: 动作同步,drop 规则 → Drop；rewrite 规则 → Rewrite（Java 端同款决策）
    for (const auto& r : st.rules) {
        if (!r.enabled) continue;
        for (const auto& tn : r.typeNames) {
            if (typeName == tn) {
                if (r.action == Action::Drop) return Outcome::Drop;
                if (r.action == Action::Rewrite) return Outcome::Rewrite;
                return Outcome::Pass;
            }
        }
    }
    return Outcome::Pass;
}

// ---------------------------------------------------------------- v1.1.6.7
bool ApplyToPacket(JNIEnv* env, jobject& packet, const std::string& typeName,
                   jclass noopCls, jmethodID noopMakeMid) {
    Outcome pact = Evaluate(typeName);
    if (pact == Outcome::Drop) {
        static std::atomic<long long> s_policyCounter{0};
        long long pn = s_policyCounter.fetch_add(1, std::memory_order_relaxed) + 1;
        if ((pn & 31) == 0)
            LogText(logtext::LT_POLICY_01, pn, typeName.c_str());
        return false;
    }
    if (pact == Outcome::Rewrite) {
        // rewrite,把原包替换为“空实现包”（getType 保留、分发 no-op），对象形态合法继续转发；
        // 与 Java 侧 makeNoopPacket 语义一致。
        static std::atomic<long long> s_rewriteCounter{0};
        long long rn = s_rewriteCounter.fetch_add(1, std::memory_order_relaxed) + 1;
        if (!noopCls || !noopMakeMid) {
            // A 端没有 B 端 Fabric jar，NoopBridge 必然缺失,只提示一次，之后静默降级 drop
            static std::atomic<bool> s_rewriteWarned{false};
            if (!s_rewriteWarned.exchange(true))
                LogText(logtext::LT_POLICY_02, typeName.c_str());
            return false;
        }
        jobject noop = env->CallStaticObjectMethod(noopCls, noopMakeMid, packet);
        if (env->ExceptionCheck() || !noop) {
            LogAndClearException(env, JniS(kJ_0462));
            if ((rn & 31) == 1)
                LogText(logtext::LT_POLICY_03, typeName.c_str());
            return false;
        }
        packet = noop;
        if ((rn & 31) == 0)
            LogText(logtext::LT_POLICY_04, rn, typeName.c_str());
        return true;
    }
    return true;
}

} // namespace policy_rules
