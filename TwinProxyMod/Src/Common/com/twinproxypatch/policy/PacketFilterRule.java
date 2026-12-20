package com.twinproxypatch.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;

/* 包过滤规则（借鉴 Vape InventoryFilterRule / Value 体系）： */
public final class PacketFilterRule {

    private String name;
    // v1.0.8.5: Vape Value enabled 语义,规则可停用但不删除（GUI 勾选联动）
    private boolean enabled = true;
    // v1.0.8.5: Vape MinecraftVersionConstraint 语义,规则适用的 MC 版本区间，空 = 不限
    private String minVersion = "";
    private String maxVersion = "";
    private int priority;
    private PacketFilterAction action = PacketFilterAction.PASS;
    private List<PacketFilterCondition> conditions = new ArrayList<>();

    public PacketFilterRule() {
    }

    public PacketFilterRule(String name, int priority, PacketFilterAction action) {
        this.name = name;
        this.priority = priority;
        this.action = action;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getMinVersion() {
        return minVersion;
    }

    public void setMinVersion(String minVersion) {
        this.minVersion = minVersion == null ? "" : minVersion;
    }

    public String getMaxVersion() {
        return maxVersion;
    }

    public void setMaxVersion(String maxVersion) {
        this.maxVersion = maxVersion == null ? "" : maxVersion;
    }

    /** 版本约束判断（Vape MinecraftVersionConstraint）；cur 未知时放行 */
    public boolean versionOk(String currentVersion) {
        return VersionUtil.inRange(currentVersion, minVersion, maxVersion);
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int getPriority() {
        return priority;
    }

    public void setPriority(int priority) {
        this.priority = priority;
    }

    public PacketFilterAction getAction() {
        return action;
    }

    public void setAction(PacketFilterAction action) {
        this.action = action == null ? PacketFilterAction.PASS : action;
    }

    public List<PacketFilterCondition> getConditions() {
        return conditions;
    }

    public void setConditions(List<PacketFilterCondition> conditions) {
        this.conditions = conditions == null ? new ArrayList<>() : conditions;
    }

    /** 条件全部命中才算规则命中 */
    public boolean matches(int packetId, String typeName) {
        for (PacketFilterCondition c : conditions) {
            if (!c.matches(packetId, typeName)) {
                return false;
            }
        }
        return true;
    }

    /** 序列化 */
    public JsonObject toJson() {
        JsonObject obj = new JsonObject();
        obj.addProperty("name", name == null ? "" : name);
        obj.addProperty("enabled", enabled);
        if (minVersion != null && !minVersion.isEmpty()) {
            obj.addProperty("minVersion", minVersion);
        }
        if (maxVersion != null && !maxVersion.isEmpty()) {
            obj.addProperty("maxVersion", maxVersion);
        }
        obj.addProperty("priority", priority);
        obj.addProperty("action", action.getName());
        JsonArray arr = new JsonArray();
        for (PacketFilterCondition c : conditions) {
            arr.add(c.toJson());
        }
        obj.add("conditions", arr);
        return obj;
    }

    /** 反序列化 */
    public static PacketFilterRule fromJson(JsonObject obj) {
        PacketFilterRule r = new PacketFilterRule();
        r.setName(obj.has("name") ? obj.get("name").getAsString() : "");
        r.setEnabled(!obj.has("enabled") || obj.get("enabled").getAsBoolean());
        r.setMinVersion(obj.has("minVersion") ? obj.get("minVersion").getAsString() : "");
        r.setMaxVersion(obj.has("maxVersion") ? obj.get("maxVersion").getAsString() : "");
        r.setPriority(obj.has("priority") ? obj.get("priority").getAsInt() : 0);
        r.setAction(PacketFilterAction.fromName(obj.has("action") ? obj.get("action").getAsString() : null));
        List<PacketFilterCondition> conds = new ArrayList<>();
        if (obj.has("conditions") && obj.get("conditions").isJsonArray()) {
            for (com.google.gson.JsonElement el : obj.getAsJsonArray("conditions")) {
                if (el.isJsonObject()) {
                    PacketFilterCondition c = PacketFilterConditionType.fromJson(el.getAsJsonObject());
                    if (c != null) {
                        conds.add(c);
                    }
                }
            }
        }
        r.setConditions(conds);
        return r;
    }

    /** 便利构造：一条 ID 条件规则 */
    public static PacketFilterRule byPacketId(String name, int priority, int packetId, PacketFilterAction action) {
        PacketFilterRule r = new PacketFilterRule(name, priority, action);
        r.conditions.add(new PacketIdCondition(packetId));
        return r;
    }

    /** 便利构造：一条类型名条件规则 */
    public static PacketFilterRule byTypeName(String name, int priority, String typeName, PacketFilterAction action) {
        PacketFilterRule r = new PacketFilterRule(name, priority, action);
        r.conditions.add(new TypeNameCondition(typeName));
        return r;
    }

    /** 简化 JSON 输出（日志用） */
    public String brief() {
        return name + "[" + action.getName() + "]";
    }
}
