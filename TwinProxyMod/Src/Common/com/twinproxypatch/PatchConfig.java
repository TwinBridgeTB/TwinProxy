package com.twinproxypatch;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonSerializer;
import com.google.gson.reflect.TypeToken;
import com.twinproxypatch.policy.PacketFilterAction;
import com.twinproxypatch.policy.PacketFilterRule;
import com.twinproxypatch.policy.PacketFilterRuleSet;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

 /* TwinProxyPatch 统一配置（json）。v1.1.0.3: 全部配置整合到单一 TwinProxy.json, */
public class PatchConfig {

    public static volatile PatchConfig CURRENT;

    public boolean debug = true;
    public LogConfig log = new LogConfig();
    public ProtocolConfig protocol = new ProtocolConfig();
    public ReconnectConfig reconnect = new ReconnectConfig();
    public ChineseConfig chinese = new ChineseConfig();
    public ToleranceConfig tolerance = new ToleranceConfig();
    public DropConfig drop = new DropConfig();
    public PolicyConfig policy = new PolicyConfig();
    public GuiConfig gui = new GuiConfig();
    /** v1.1.0.3: 网易魔改包屏蔽 */
    public NeteaseConfig netease = new NeteaseConfig();
    /** v1.1.5.0: 包 ID 重写（架构约定：DLL 只转发，Jar 负责 ID 重写与绕过） */
    public PacketIdRewriteConfig packetIdRewrite = new PacketIdRewriteConfig();
    /** 1.3.2.3: A 端自定义实体自绘范围，命中即交 Renderer，不落原版 */
    public GeoConfig geo = new GeoConfig();

    /** 实体自绘范围：min/max 是 A 端实体类型 id；fallback 是 geo 缺失时的占位模型 */
    public static class GeoConfig {
        public int min = 151;
        public int max = 213;
        public int fallback = 165;
        /** 承载类型：B 端查不到 A 端 tid 时用它建实体，避免整包丢弃 */
        public String carrier = "armor_stand";
    }

    /** 日志 */
    public static class LogConfig {
        public boolean enabled = true;
        // v1.0.8.2: "auto"=自动解析（TWINPROXY_LOG_DIR > paths.ini 项目根 logs > 游戏目录 logs）
        public String path = "auto";
    }

    /** 协议信息 */
    public static class ProtocolConfig {
        public boolean logInfo = true;
        public boolean showToast = false;
    }

    /** 断线自动重连 */
    public static class ReconnectConfig {
        public boolean enabled = true;
        public int attempts = 3;
        public int delaySeconds = 10;
    }

    /** 中文提示 */
    public static class ChineseConfig {
        public boolean translateKick = true;
        public boolean translateToast = true;
    }

    /** 容错（注册表/标签解码失败跳过） */
    public static class ToleranceConfig {
        public boolean skipRegistry = true;
        public boolean skipTags = true;
        public boolean logDetails = true;
        public int toastEvery = 5;
    }

    /** v1.5.0: DROP 包管理（Hook 吞包开关,网易魔改端存在、原版 B 端解码失败的包） */
    /* v1.2.3.5: 迁移遗留字段,自 v1.0.8.4 起不再直接驱动吞包，只在 policy.rules */
    public static class DropConfig {
        public boolean setBorderSize = true;
        public boolean setBorderLerpSize = true;
        public boolean setBorderLeapSize = true;
        public boolean removeMobEffect = true;
    }

    /* v1.0.8.4: 包过滤规则集（借鉴 Vape InvCleaner 规则引擎）。 */
    public static class PolicyConfig {
        public boolean enabled = true;
        public PacketFilterRuleSet rules = PacketFilterRuleSet.defaults();
        // v1.0.8.5: Vape MinecraftVersionConstraint 借鉴,当前 MC 版本。
        // 自动取 FabricLoader.getGameVersion()；Agent/非 Fabric 环境可在此手动覆盖，
        // 用于规则 minVersion/maxVersion 区间过滤。
        public String targetVersion = "";
    }

    /* v1.1.5.0: 包 ID 重写配置。方向语义（按数据流向，不看谁是谁）： */
    public static class PacketIdRewriteConfig {
        public boolean enabled = true;
        /** 上行 A→B 默认关：ViaFabricPlus 已做协议翻译时不需要二次改写，误开会让发包 ID 错位 */
        public boolean outbound = false;
        public boolean fallbackForward = true;
        // v1.2.3.5: 删除 logRewrite,全工程无读取点（重写日志一直按 debug 开关走），
        // 留着只会让人以为关掉它就能静音，实际改了不起任何作用。
    }

    /** Gson 自定义适配器：PacketFilterRuleSet 手动 toJson/fromJson（条件为抽象类，Gson 无法直接反序列化） */
    private static final class RuleSetAdapter
            implements JsonSerializer<PacketFilterRuleSet>, JsonDeserializer<PacketFilterRuleSet> {
        @Override
        public JsonElement serialize(PacketFilterRuleSet src, Type typeOfSrc, JsonSerializationContext context) {
            return src.toJson();
        }

        @Override
        public PacketFilterRuleSet deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) {
            return PacketFilterRuleSet.fromJson(json.getAsJsonObject());
        }
    }

    private static Gson gson() {
        return new GsonBuilder().setPrettyPrinting()
                .registerTypeAdapter(PacketFilterRuleSet.class, new RuleSetAdapter())
                .create();
    }

    /** v1.5.0: 控制面板（Swing GUI） */
    public static class GuiConfig {
        public boolean autoShow = true;
        // v1.2.3.6: 这两个字段恢复并真正接线,由 EXE 内嵌 Web 面板（127.0.0.1:60215）读取，
        // 控制 /api/log 的刷新间隔与显示行数。此前它们是硬编码（500ms / 500 行），
        // 配置里改了没有任何反应；v1.2.3.5 一度当作死字段删除，方向是错的，现在补回。
        // 调快：logRefreshMs=200；想多看历史：logTailLines 最大 4000。
        public int logRefreshMs = 300;
        public int logTailLines = 800;
    }

    /** v1.1.0.3: 网易魔改包屏蔽（原版 B 端解码失败的网易魔改包总开关） */
    public static class NeteaseConfig {
        // true=屏蔽：set_border_size/lerp/leap、remove_mob_effect 等网易魔改包一律丢弃（不依赖 policy 规则）
        // false=放行：仅 policy 规则引擎生效
        public boolean blockMagicPackets = true;
        // v1.1.0.4: 用户自定义屏蔽包 ID（int 包 ID 列表）；blockMagicPackets=true 时内置黑名单 + 此列表一并生效
        public List<Integer> blockPacketIds = new ArrayList<>();
        // v1.3.1.2: 解不出的包直接吸收（核心状态包除外），不再逐条报错踢人
        public boolean absorbUnknown = true;
    }

    // v1.1.0.3: 统一配置文件,%APPDATA%\TwinProxy\TwinProxy.json（与 DLL 端 policy_rules
    // 同一约定；反射 DLL 拿不到自身路径，靠 APPDATA 定位）。无 APPDATA 时回退工作目录 TwinProxy.json。
    // v1.1.1.3: 固定读真实用户 Roaming,用 user.home（JVM 取真实用户目录，不受 APPDATA 环境变量
    // 重定向影响），保证 DLL/Agent/Mod 三端只读 C:\Users\<user>\AppData\Roaming\TwinProxy\TwinProxy.json。
    public static Path configFile() {
        try {
            String home = System.getProperty("user.home");
            if (home != null && !home.isEmpty()) {
                return Paths.get(home, "AppData", "Roaming", "TwinProxy", "TwinProxy.json");
            }
        } catch (Throwable ignored) {
        }
        try {
            String appdata = System.getenv("APPDATA");
            if (appdata != null && !appdata.isEmpty()) {
                return Paths.get(appdata, "TwinProxy", "TwinProxy.json");
            }
        } catch (Throwable ignored) {
            // 回退工作目录
        }
        return Paths.get("TwinProxy.json");
    }

    // ================= v1.4.1 热重载 =================
    private static long lastMtime = -1;
    private static long lastSize = -1;

    /** 读取配置；文件不存在则写入默认值。失败时回退默认。 */
    public static void load() {
        Path f = configFile();
        Gson g = gson();
        boolean existed = Files.exists(f);
        try {
            if (existed) {
                String text = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
                PatchConfig loaded = g.fromJson(text, PatchConfig.class);
                CURRENT = loaded != null ? loaded : new PatchConfig();
            } else {
                // v1.1.0.3: 统一 TwinProxy.json 不存在,尝试从旧配置迁移
                // （旧 twinproxypatch.json 主配置），失败则全默认
                CURRENT = migrateLegacy();
            }
            if (CURRENT.log == null) CURRENT.log = new LogConfig();
            if (CURRENT.protocol == null) CURRENT.protocol = new ProtocolConfig();
            if (CURRENT.reconnect == null) CURRENT.reconnect = new ReconnectConfig();
            if (CURRENT.chinese == null) CURRENT.chinese = new ChineseConfig();
            if (CURRENT.tolerance == null) CURRENT.tolerance = new ToleranceConfig();
            if (CURRENT.drop == null) CURRENT.drop = new DropConfig();
            if (CURRENT.policy == null) CURRENT.policy = new PolicyConfig();
            if (CURRENT.gui == null) CURRENT.gui = new GuiConfig();
            if (CURRENT.netease == null) CURRENT.netease = new NeteaseConfig();
            // v1.1.6.3: 这一段此前漏了兜底,配置里写成 "packetIdRewrite": null，或被人手工删成 null 时，
            // 会被原样写回盘，后续任何新增调用点忘判空就是 NPE。
            if (CURRENT.packetIdRewrite == null) CURRENT.packetIdRewrite = new PacketIdRewriteConfig();
            if (CURRENT.geo == null) CURRENT.geo = new GeoConfig();
            // v1.2.3.5: 只有 rules 字段整个缺失（解析成 null）才按 legacy 布尔重建。
            // 旧条件含 rules.isEmpty()，导致用户把 6 条规则删干净后，每次热重载/重启都被
            // 这四段布尔重新灌回 5 条,规则删不掉，看着像"删了没用"。
            // 现在空数组 [] 视为用户主动清空，尊重；只在 null（字段缺失/写坏）时迁移。
            if (CURRENT.policy.rules == null) {
                PacketFilterRuleSet legacy = new PacketFilterRuleSet();
                if (CURRENT.drop.setBorderSize) {
                    legacy.addRule(PacketFilterRule.byTypeName("set_border_size",
                            100, "clientbound/minecraft:set_border_size", PacketFilterAction.DROP));
                }
                if (CURRENT.drop.setBorderLerpSize) {
                    legacy.addRule(PacketFilterRule.byTypeName("set_border_lerp_size",
                            95, "clientbound/minecraft:set_border_lerp_size", PacketFilterAction.DROP));
                }
                if (CURRENT.drop.setBorderLeapSize) {
                    legacy.addRule(PacketFilterRule.byTypeName("set_border_leap_size",
                            90, "clientbound/minecraft:set_border_leap_size", PacketFilterAction.DROP));
                }
                if (CURRENT.drop.removeMobEffect) {
                    legacy.addRule(PacketFilterRule.byTypeName("remove_mob_effect",
                            80, "clientbound/minecraft:remove_mob_effect", PacketFilterAction.DROP));
                    // v1.1.1.6: 包ID兜底 71→76（B 端 1.21.11 remove_mob_effect 实为 id=76）
                    legacy.addRule(PacketFilterRule.byPacketId("remove_mob_effect_id76",
                            70, 76, PacketFilterAction.DROP));
                }
                CURRENT.policy.rules = PacketFilterRuleSet.safe(legacy);
            } else if (CURRENT.policy.rules.getRules().isEmpty()) {
                // 规则被人为清空：网易魔改包仍由 netease.blockMagicPackets 兜住，
                // 但 policy 层一律放行,这里留一条痕迹，免得上线后拿不到线索。
                PatchLog.warn("【配置】policy.rules 为空：规则层全部放行"
                        + "（魔改包屏蔽仍受 netease.blockMagicPackets 控制）");
            }
            // v1.2.3.5: drop 四布尔已降级为迁移遗留，按规则实际内容回写，
            // 避免 json 上写着 setBorderSize=true 而 rules 里并没有这条的错觉。
            syncDropFlags();
            if (!existed) {
                // v1.1.2.1: 只在首次生成配置时写盘。原先每次 load 都把自己序列化写回，
                // agent 与 Mod 各持一份 PatchConfig，任一方写盘都会改动 mtime，
                // 另一方随即判定"配置变了"再次 reload 再写盘，形成每 2 秒互相触发的刷屏死循环。
                try {
                    if (f.getParent() != null) Files.createDirectories(f.getParent());
                    Files.write(f, g.toJson(CURRENT).getBytes(StandardCharsets.UTF_8));
                } catch (Exception ignored) {
                }
            }
            try {
                // 记录盘上真实基准，避免下一轮 reloadIfChanged 重复重载
                lastMtime = Files.getLastModifiedTime(f).toMillis();
                lastSize = Files.size(f);
            } catch (Exception ignored) {
            }
        } catch (Exception e) {
            // v1.1.0.5: 配置文件损坏（JSON 解析失败）,回退默认并写回修复，
            // 与 EXE EnsureDefaultConfig 同语义：保证盘上永远是合法可读的配置
            CURRENT = new PatchConfig();
            try {
                if (f.getParent() != null) Files.createDirectories(f.getParent());
                Files.write(f, g.toJson(CURRENT).getBytes(StandardCharsets.UTF_8));
                lastMtime = Files.getLastModifiedTime(f).toMillis();
                lastSize = Files.size(f);
            } catch (Exception ignored) {
            }
        }
    }

    /* v1.2.3.5: 让 legacy drop 四布尔与 policy.rules 保持一致。 */
    private static void syncDropFlags() {
        try {
            if (CURRENT == null || CURRENT.drop == null || CURRENT.policy == null) return;
            PacketFilterRuleSet rs = CURRENT.policy.rules;
            CURRENT.drop.setBorderSize = hasEnabledRule(rs, "set_border_size");
            CURRENT.drop.setBorderLerpSize = hasEnabledRule(rs, "set_border_lerp_size");
            CURRENT.drop.setBorderLeapSize = hasEnabledRule(rs, "set_border_leap_size");
            CURRENT.drop.removeMobEffect = hasEnabledRule(rs, "remove_mob_effect");
        } catch (Throwable t) {
            PatchLog.warn("【配置】drop 遗留布尔同步失败: " + t);
        }
    }

    private static boolean hasEnabledRule(PacketFilterRuleSet rs, String name) {
        if (rs == null || rs.getRules() == null) return false;
        for (PacketFilterRule r : rs.getRules()) {
            if (r != null && name.equals(r.getName())) return r.isEnabled();
        }
        return false;
    }

    /* v1.1.0.3: 旧配置迁移,统一 TwinProxy.json 首次创建时， */
    private static PatchConfig migrateLegacy() {
        PatchConfig cfg = new PatchConfig();
        // 1) 旧主配置 twinproxypatch.json
        try {
            Path legacyMain = Paths.get("twinproxypatch.json");
            try {
                net.fabricmc.loader.api.FabricLoader fl = net.fabricmc.loader.api.FabricLoader.getInstance();
                Path dir = fl.getConfigDir();
                if (dir != null) legacyMain = dir.resolve("twinproxypatch.json");
            } catch (Throwable ignored) {
            }
            if (Files.exists(legacyMain)) {
                String text = new String(Files.readAllBytes(legacyMain), StandardCharsets.UTF_8);
                PatchConfig old = gson().fromJson(text, PatchConfig.class);
                if (old != null) {
                    cfg = old;
                    PatchLog.info("【配置】已迁移旧配置: " + legacyMain);
                }
            }
        } catch (Throwable t) {
            PatchLog.warn("【配置】迁移旧主配置失败: " + t);
        }
        return cfg;
    }

    /** 配置热重载时忽略：避免 GUI 保存触发热重载死循环 */
    public static volatile long savedAtMtime = -1;
    public static volatile long savedAtSize = -1;

    /** v1.5.0: 控制面板保存,把 CURRENT 写回 json，并记录基准避免自触发热重载 */
    public static void save() {
        // v1.1.6.3: 未初始化就把 CURRENT 写盘，json 里会留下字面 null，
        // 下次 load() 解析出 null 直接掉默认值，等于把用户配置清空。
        if (CURRENT == null) CURRENT = new PatchConfig();
        Path f = configFile();
        Gson g = gson();
        try {
            if (f.getParent() != null) Files.createDirectories(f.getParent());
            Files.write(f, g.toJson(CURRENT).getBytes(StandardCharsets.UTF_8));
            savedAtMtime = Files.getLastModifiedTime(f).toMillis();
            savedAtSize = Files.size(f);
            lastMtime = savedAtMtime;
            lastSize = savedAtSize;
        } catch (Exception e) {
            PatchLog.warn("【配置】保存失败: " + e);
        }
    }

    /* v1.4.1: 配置文件热重载。mtime/size 变化时重新 load()。 */
    public static boolean reloadIfChanged() {
        Path f = configFile();
        try {
            if (!Files.exists(f)) {
                return false;
            }
            long mt = Files.getLastModifiedTime(f).toMillis();
            long sz = Files.size(f);
            if (mt == lastMtime && sz == lastSize) {
                return false;
            }
            PatchConfig old = CURRENT;
            load();
            try {
                PatchLog.info("【配置】TwinProxy.json 热重载完成"
                        + (old != null ? " (reconnect=" + CURRENT.reconnect.enabled
                        + ", skipRegistry=" + CURRENT.tolerance.skipRegistry
                        + ", translateKick=" + CURRENT.chinese.translateKick + ")" : ""));
            } catch (Throwable t) {
                // 日志记录失败不影响热重载本身,保持静默
                System.out.println("【配置】热重载完成（日志记录失败: " + t + "）");
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
