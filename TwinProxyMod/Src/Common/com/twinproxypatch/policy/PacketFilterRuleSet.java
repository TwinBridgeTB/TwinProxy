package com.twinproxypatch.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.twinproxypatch.PatchLog;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.List;

// ==================== PacketFilterRuleSet.java ====================
/* 包过滤规则集（借鉴 Vape InventoryFilterPresetRegistry + Registry 优先级设计）： */
public final class PacketFilterRuleSet {

    private List<PacketFilterRule> rules = new ArrayList<>();

    public PacketFilterRuleSet() {
    }

    public List<PacketFilterRule> getRules() {
        return rules;
    }

    public void setRules(List<PacketFilterRule> rules) {
        this.rules = rules == null ? new ArrayList<>() : rules;
    }

    public void addRule(PacketFilterRule rule) {
        if (rule != null) {
            rules.add(rule);
        }
    }

    /** 按名称查规则是否存在（GUI 开关状态用） */
    public boolean hasRule(String name) {
        for (PacketFilterRule r : rules) {
            if (name != null && name.equals(r.getName())) {
                return true;
            }
        }
        return false;
    }

    /** 按名称移除规则 */
    public void removeRule(String name) {
        rules.removeIf(r -> name != null && name.equals(r.getName()));
    }

    /** 存在同名则替换，否则新增（GUI 开关保存用） */
    public void upsertRule(PacketFilterRule rule) {
        if (rule == null) {
            return;
        }
        for (int i = 0; i < rules.size(); i++) {
            if (rule.getName() != null && rule.getName().equals(rules.get(i).getName())) {
                rules.set(i, rule);
                return;
            }
        }
        rules.add(rule);
    }

    /** 按名称取规则；不存在返回 null */
    public PacketFilterRule getRule(String name) {
        for (PacketFilterRule r : rules) {
            if (name != null && name.equals(r.getName())) {
                return r;
            }
        }
        return null;
    }

    /* 匹配入口：按 priority 降序检查，返回第一条命中规则的动作。 */
    public PacketFilterAction findAction(int packetId, String typeName) {
        return findAction(packetId, typeName, null);
    }

    public PacketFilterAction findAction(int packetId, String typeName, String currentVersion) {
        PacketFilterRule hit = findMatchingRule(packetId, typeName, currentVersion);
        return hit != null ? hit.getAction() : PacketFilterAction.PASS;
    }

    /** 是否包含 DROP 命中（供 Hook 判断吞包）；返回 null 表示透传 */
    public PacketFilterRule findMatchingRule(int packetId, String typeName) {
        return findMatchingRule(packetId, typeName, null);
    }

    public PacketFilterRule findMatchingRule(int packetId, String typeName, String currentVersion) {
        for (PacketFilterRule r : sorted()) {
            if (!r.isEnabled()) {
                continue;
            }
            if (!r.versionOk(currentVersion)) {
                continue;
            }
            if (r.matches(packetId, typeName)) {
                return r;
            }
        }
        return null;
    }

    private List<PacketFilterRule> sorted() {
        List<PacketFilterRule> copy = new ArrayList<>(rules);
        copy.sort(Comparator.comparingInt(PacketFilterRule::getPriority).reversed());
        return copy;
    }

    /** 序列化 */
    public JsonObject toJson() {
        JsonObject obj = new JsonObject();
        JsonArray arr = new JsonArray();
        for (PacketFilterRule r : rules) {
            arr.add(r.toJson());
        }
        obj.add("rules", arr);
        return obj;
    }

    /** 反序列化 */
    public static PacketFilterRuleSet fromJson(JsonObject obj) {
        PacketFilterRuleSet set = new PacketFilterRuleSet();
        if (obj == null) {
            return set;
        }
        if (obj.has("rules") && obj.get("rules").isJsonArray()) {
            for (com.google.gson.JsonElement el : obj.getAsJsonArray("rules")) {
                if (el.isJsonObject()) {
                    set.addRule(PacketFilterRule.fromJson(el.getAsJsonObject()));
                }
            }
        }
        return set;
    }

    /* 默认规则集,保持 v1.0.8.3 及之前的吞包行为完全不变： */
    public static PacketFilterRuleSet defaults() {
        PacketFilterRuleSet set = new PacketFilterRuleSet();
        set.addRule(PacketFilterRule.byTypeName("set_border_size",
                100, "clientbound/minecraft:set_border_size", PacketFilterAction.DROP));
        // v1.0.9.5: Via 自产世界边界插值包（1.21.9/10 服务器无此包）转换残缺，按类型名吞
        set.addRule(PacketFilterRule.byTypeName("set_border_lerp_size",
                95, "clientbound/minecraft:set_border_lerp_size", PacketFilterAction.DROP));
        set.addRule(PacketFilterRule.byTypeName("set_border_leap_size",
                90, "clientbound/minecraft:set_border_leap_size", PacketFilterAction.DROP));
        set.addRule(PacketFilterRule.byTypeName("remove_mob_effect",
                80, "clientbound/minecraft:remove_mob_effect", PacketFilterAction.DROP));
        // v1.1.1.6: 包ID兜底 71→76,B 端 1.21.11 协议表 remove_mob_effect 实为 id=76
        // （断线定位日志实锤：id=76 type=clientbound/minecraft:remove_mob_effect）
        set.addRule(PacketFilterRule.byPacketId("remove_mob_effect_id71",
                70, 76, PacketFilterAction.DROP));
        return set;
    }

    /** 按名称取默认规则模板（GUI 开关恢复用）；未知名称返回 null */
    public static PacketFilterRule defaultRule(String name) {
        if ("set_border_size".equals(name)) {
            return PacketFilterRule.byTypeName("set_border_size",
                    100, "clientbound/minecraft:set_border_size", PacketFilterAction.DROP);
        }
        if ("set_border_lerp_size".equals(name)) {
            return PacketFilterRule.byTypeName("set_border_lerp_size",
                    95, "clientbound/minecraft:set_border_lerp_size", PacketFilterAction.DROP);
        }
        if ("set_border_leap_size".equals(name)) {
            return PacketFilterRule.byTypeName("set_border_leap_size",
                    90, "clientbound/minecraft:set_border_leap_size", PacketFilterAction.DROP);
        }
        if ("remove_mob_effect".equals(name)) {
            return PacketFilterRule.byTypeName("remove_mob_effect",
                    80, "clientbound/minecraft:remove_mob_effect", PacketFilterAction.DROP);
        }
        if ("remove_mob_effect_id71".equals(name)) {
            // v1.1.1.6: 包ID兜底 71→76（B 端 1.21.11 实际 ID）
            return PacketFilterRule.byPacketId("remove_mob_effect_id71",
                    70, 76, PacketFilterAction.DROP);
        }
        return null;
    }

    /** 日志辅助：规则清单 */
    public String brief() {
        StringBuilder sb = new StringBuilder();
        for (PacketFilterRule r : rules) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(r.brief());
        }
        return sb.toString();
    }

    /** 空规则集兜底 */
    public static PacketFilterRuleSet safe(PacketFilterRuleSet set) {
        if (set == null || set.rules == null || set.rules.isEmpty()) {
            return defaults();
        }
        return set;
    }

    /** 吞包时输出命中规则（供日志） */
    public void logMatch(int packetId, String typeName, PacketFilterAction action) {
        PacketFilterRule hit = findMatchingRule(packetId, typeName);
        PatchLog.info("policy: " + (hit != null ? hit.brief() : "?")
                + " -> " + action.getName() + " (id=" + packetId + ", type=" + typeName + ")");
    }
}

// ==================== [merged] PacketFilterCondition.java ====================
/* 包过滤条件（借鉴 Vape InvCleaner 的 InventoryFilterCondition<T> 设计）： */
abstract class PacketFilterCondition implements Cloneable {

    /** 条件类型（用于 JSON 反序列化分发） */
    public abstract PacketFilterConditionType getType();

    /** 判定是否命中 */
    public abstract boolean matches(int packetId, String typeName);

    /** 序列化（子类把自身字段写进 obj，type 由 getType 负责） */
    public abstract void writeJson(JsonObject obj);

    /** 反序列化（由 PacketFilterConditionType.jsonFactory 分发） */
    public abstract PacketFilterCondition copy();

    @Override
    public PacketFilterCondition clone() {
        try {
            return (PacketFilterCondition) super.clone();
        } catch (CloneNotSupportedException e) {
            return copy();
        }
    }

    /** 序列化入口：带 type 字段的完整 JSON */
    public final JsonObject toJson() {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", getType().getName());
        writeJson(obj);
        return obj;
    }
}

// ==================== [merged] PacketFilterConditionType.java ====================
/* 包过滤条件类型注册表（借鉴 Vape InventoryFilterConditionType）： */
enum PacketFilterConditionType {

    PACKET_ID("packet_id", "包ID精确匹配",
            PacketIdCondition::new,
            PacketIdCondition::fromJson),

    TYPE_NAME("type_name", "类型名精确匹配",
            TypeNameCondition::new,
            TypeNameCondition::fromJson);

    private final String name;
    private final String description;
    private final Supplier<? extends PacketFilterCondition> factory;
    private final Function<JsonObject, ? extends PacketFilterCondition> jsonFactory;

    PacketFilterConditionType(String name, String description,
                              Supplier<? extends PacketFilterCondition> factory,
                              Function<JsonObject, ? extends PacketFilterCondition> jsonFactory) {
        this.name = name;
        this.description = description;
        this.factory = factory;
        this.jsonFactory = jsonFactory;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public Supplier<? extends PacketFilterCondition> getFactory() {
        return factory;
    }

    public Function<JsonObject, ? extends PacketFilterCondition> getJsonFactory() {
        return jsonFactory;
    }

    /** 按名称查类型；未知回退 PACKET_ID（安全默认） */
    public static PacketFilterConditionType fromName(String s) {
        if (s == null) {
            return PACKET_ID;
        }
        for (PacketFilterConditionType t : values()) {
            if (t.name.equalsIgnoreCase(s.trim())) {
                return t;
            }
        }
        return PACKET_ID;
    }

    /** 反序列化入口：读 JsonObject 的 "type" 字段分发到对应工厂 */
    public static PacketFilterCondition fromJson(JsonObject obj) {
        PacketFilterConditionType type = fromName(obj.has("type") ? obj.get("type").getAsString() : null);
        Function<JsonObject, ? extends PacketFilterCondition> f = type.getJsonFactory();
        if (f == null) {
            return null;
        }
        return f.apply(obj);
    }
}

// ==================== [merged] PacketIdCondition.java ====================
/* 包ID条件：网易包 ID 精确匹配。 */
final class PacketIdCondition extends PacketFilterCondition {

    private int packetId;

    public PacketIdCondition() {
        this.packetId = -1;
    }

    public PacketIdCondition(int packetId) {
        this.packetId = packetId;
    }

    public int getPacketId() {
        return packetId;
    }

    @Override
    public PacketFilterConditionType getType() {
        return PacketFilterConditionType.PACKET_ID;
    }

    @Override
    public boolean matches(int id, String typeName) {
        return id >= 0 && id == packetId;
    }

    @Override
    public void writeJson(JsonObject obj) {
        obj.addProperty("packetId", packetId);
    }

    @Override
    public PacketFilterCondition copy() {
        return new PacketIdCondition(packetId);
    }

    /** JSON 反序列化工厂 */
    public static PacketFilterCondition fromJson(JsonObject obj) {
        return new PacketIdCondition(obj.has("packetId") ? obj.get("packetId").getAsInt() : -1);
    }

    @Override
    public String toString() {
        return "packet_id==" + packetId;
    }
}

// ==================== [merged] TypeNameCondition.java ====================
/* 类型名条件：包类型名精确匹配（如 "clientbound/minecraft:set_border_size"）。 */
final class TypeNameCondition extends PacketFilterCondition {

    private String typeName;

    public TypeNameCondition() {
        this.typeName = "";
    }

    public TypeNameCondition(String typeName) {
        this.typeName = typeName == null ? "" : typeName;
    }

    public String getTypeName() {
        return typeName;
    }

    @Override
    public PacketFilterConditionType getType() {
        return PacketFilterConditionType.TYPE_NAME;
    }

    @Override
    public boolean matches(int id, String name) {
        return name != null && typeName.length() > 0 && typeName.equals(name);
    }

    @Override
    public void writeJson(JsonObject obj) {
        obj.addProperty("typeName", typeName);
    }

    @Override
    public PacketFilterCondition copy() {
        return new TypeNameCondition(typeName);
    }

    /** JSON 反序列化工厂 */
    public static PacketFilterCondition fromJson(JsonObject obj) {
        return new TypeNameCondition(obj.has("typeName") ? obj.get("typeName").getAsString() : "");
    }

    @Override
    public String toString() {
        return "type==" + typeName;
    }
}

// ==================== [merged] VersionUtil.java ====================
/* v1.0.8.5: Vape Value 体系借鉴,规则级版本约束（minVersion/maxVersion）的语义版本比较。 */
final class VersionUtil {

    private VersionUtil() {
    }

    /** 语义版本比较：a < b 返回负数，相等 0，a > b 正数。未知/非数字段按 0 处理。 */
    public static int compare(String a, String b) {
        if (a == null || b == null) {
            return 0;
        }
        String[] pa = a.trim().split("\\.");
        String[] pb = b.trim().split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int na = parse(i < pa.length ? pa[i] : "0");
            int nb = parse(i < pb.length ? pb[i] : "0");
            if (na != nb) {
                return na < nb ? -1 : 1;
            }
        }
        return 0;
    }

    /** 判断 cur 是否在 [min, max] 区间内；min/max 为空表示该侧不限；cur 未知时放行。 */
    public static boolean inRange(String cur, String min, String max) {
        if (cur == null || cur.trim().isEmpty()) {
            return true;
        }
        if (min != null && !min.trim().isEmpty() && compare(cur, min) < 0) {
            return false;
        }
        if (max != null && !max.trim().isEmpty() && compare(cur, max) > 0) {
            return false;
        }
        return true;
    }

    private static int parse(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
