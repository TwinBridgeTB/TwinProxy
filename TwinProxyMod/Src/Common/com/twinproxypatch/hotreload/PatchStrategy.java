package com.twinproxypatch.hotreload;

import com.twinproxypatch.PatchConfig;
import com.twinproxypatch.PatchCore;
import com.twinproxypatch.PatchLog;
import com.twinproxypatch.policy.PacketFilterAction;
import com.twinproxypatch.policy.PacketFilterRule;
import com.twinproxypatch.policy.PacketFilterRuleSet;
import com.twinproxypatch.Translation;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Set;

// ==================== PatchStrategy.java ====================
/* v1.0.8.6: 运行中热重载策略接口（Vape Value 体系借鉴,决策外置、运行中可换实现）。 */
public interface PatchStrategy {

    /** filterPacket 返回值：透传 */
    int PASS = 0;
    /** filterPacket 返回值：吞包（丢弃，不进解码） */
    int DROP = 1;

    /** 策略名称/版本描述（日志与 Web 面板展示用） */
    String name();

    /* 包过滤决策。默认实现转发到内置规则引擎（统一 TwinProxy.json policy.rules）。 */
    int filterPacket(int id, String typeName, String version);

    /** 是否启用断线原因翻译 */
    boolean shouldTranslateKick();

    /** 断线原因翻译；无译文返回 null */
    String translateKick(String raw);

    /** 是否启用注册表包容错（skipRegistry） */
    boolean shouldSkipRegistry();

    /** 是否启用标签包容错（skipTags） */
    boolean shouldSkipTags();

    /* 未知包 ID 是否记录（打印警告）。 */
    boolean logUnknownId(int id, int entries);
}

// ==================== [merged] DefaultStrategy.java ====================
/* v1.0.8.6: 默认策略,转发现有全部决策逻辑（规则引擎/容错开关/踢人翻译/未知包去重）。 */
final class DefaultStrategy implements PatchStrategy {

    /** 未知包 ID 去重记录（原 Hook 逻辑迁移至此，避免同一 ID 反复刷日志） */
    private static final Set<Integer> UNKNOWN_IDS = ConcurrentHashMap.newKeySet();
    private static final int MAX_UNKNOWN_LOG = 32;

    public String name() {
        return "default";
    }

    public int filterPacket(int id, String typeName, String version) {
        PatchConfig c = PatchConfig.CURRENT;
        if (c == null) {
            return PatchStrategy.PASS;
        }
        // v1.1.0.3: 屏蔽网易魔改包,内置黑名单（set_border_size/lerp/leap、remove_mob_effect + id76）
        // v1.1.1.6: 内置黑名单尊重用户规则,控制面板把同名规则置 enabled=false 则放行
        // （此前"强制生效、不看用户规则"，导致控制面板 DROP 开关形同虚设）
        if (c.netease != null && c.netease.blockMagicPackets) {
            PacketFilterRuleSet userRules = PacketFilterRuleSet.safe(
                    c.policy != null ? c.policy.rules : null);
            for (PacketFilterRule r : PacketFilterRuleSet.defaults().getRules()) {
                PacketFilterRule userOverride = userRules.getRule(r.getName());
                if (userOverride != null && !userOverride.isEnabled()) {
                    continue; // 用户显式禁用该规则 → 内置黑名单放行
                }
                if (r.isEnabled() && r.versionOk(version) && r.matches(id, typeName)) {
                    return r.getAction() == PacketFilterAction.DROP ? PatchStrategy.DROP : PatchStrategy.PASS;
                }
            }
            // v1.1.0.4: 用户自定义包 ID 屏蔽（netease.blockPacketIds），总开关开启时一并生效
            if (c.netease.blockPacketIds != null && !c.netease.blockPacketIds.isEmpty()
                    && c.netease.blockPacketIds.contains(id)) {
                return PatchStrategy.DROP;
            }
        }
        if (c.policy == null || !c.policy.enabled) {
            return PatchStrategy.PASS;
        }
        PacketFilterAction act = PacketFilterRuleSet.safe(c.policy.rules)
                .findAction(id, typeName, version);
        return act == PacketFilterAction.DROP ? PatchStrategy.DROP : PatchStrategy.PASS;
    }

    public boolean shouldTranslateKick() {
        return PatchCore.shouldTranslateKick();
    }

    public String translateKick(String raw) {
        return Translation.translateKick(raw);
    }

    public boolean shouldSkipRegistry() {
        return PatchCore.skipRegistryEnabled();
    }

    public boolean shouldSkipTags() {
        return PatchCore.skipTagsEnabled();
    }

    public boolean logUnknownId(int id, int entries) {
        if (UNKNOWN_IDS.size() >= MAX_UNKNOWN_LOG) {
            return false;
        }
        return UNKNOWN_IDS.add(id);
    }
}

// ==================== [merged] HotReloadDaemon.java ====================
/* v1.0.8.6: 后台热重载守护,每 2 秒检查一次 hotload 目录： */
final class HotReloadDaemon {

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final long SCAN_INTERVAL_MS = 2000L;
    private static long lastDirStamp = 0L;

    private HotReloadDaemon() {
    }

    /** 启动守护线程（幂等） */
    public static void start() {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        // v1.2.3.5: 先建目录再起线程。原实现只轮询 hotloadDir()，而该目录从未被创建，
        // 于是每 2 秒扫一条不存在的路径、reload.flag 与 strategy-*.jar 两条通路都无从触发。
        ensureDir();
        Thread t = new Thread(HotReloadDaemon::loop, "twinproxy-hotreload");
        t.setDaemon(true);
        t.start();
    }

    /** v1.2.3.5: 确保 hotload 目录存在，并留一份说明（只写一次，不覆盖用户文件） */
    private static void ensureDir() {
        try {
            Path dir = StrategyLoader.hotloadDir();
            if (dir == null) {
                return;
            }
            if (!Files.isDirectory(dir)) {
                Files.createDirectories(dir);
                PatchLog.info("hotreload: 已创建策略插件目录 " + dir);
            }
            Path readme = dir.resolve("README.txt");
            if (!Files.exists(readme)) {
                String text = "TwinProxy 策略热重载目录\r\n"
                        + "\r\n"
                        + "1) 放 strategy-<版本>.jar（实现 com.twinproxypatch.hotreload.StrategyImpl），\r\n"
                        + "   守护线程发现更新的 jar 后自动装为活动策略，失败自动保留旧策略。\r\n"
                        + "2) 手动触发重载：在本目录新建任意内容的 reload.flag，被检测后自动删除并重载。\r\n"
                        + "3) 守护线程每 2 秒检查一次，放入文件后 2 秒内生效。\r\n";
                Files.write(readme, text.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            PatchLog.warn("hotreload: 目录初始化失败 " + t);
        }
    }

    /** 目录指纹：文件名 + 大小 + 修改时间，同名 jar 被覆盖也能看出来 */
    private static long dirStamp(Path dir) {
        long stamp = 17L;
        File[] files = dir.toFile().listFiles();
        if (files != null) {
            for (File f : files) {
                stamp = stamp * 31 + f.getName().hashCode();
                stamp = stamp * 31 + f.lastModified();
                stamp = stamp * 31 + f.length();
            }
        }
        return stamp;
    }

    private static void loop() {
        while (true) {
            try {
                // v1.2.3.6: 固定 2 秒。v1.2.3.5 一度按"目录没变化"退避到 30 秒，
                // 实测观感是"丢进插件半天不生效",而指纹判重已经把空目录开销压到
                // 一次 listFiles，退避纯属多余，实时性优先。
                Thread.sleep(SCAN_INTERVAL_MS);
            } catch (InterruptedException e) {
                return;
            }
            try {
                Path dir = StrategyLoader.hotloadDir();
                if (dir == null) {
                    continue;
                }
                if (!Files.isDirectory(dir)) {
                    ensureDir();
                }
                File flag = dir.resolve("reload.flag").toFile();
                if (flag.isFile()) {
                    flag.delete();
                    PatchLog.info("hotreload: 检测到 reload.flag, 触发重载");
                    StrategyGateway.reload();
                    lastDirStamp = dirStamp(dir);
                    continue;
                }
                long stamp = dirStamp(dir);
                if (stamp == lastDirStamp) {
                    // 目录没变化就不调 reload(),省掉每轮的判重与 reload 调用
                    continue;
                }
                lastDirStamp = stamp;
                // v1.0.8.6: 修复"每 2 秒重复加载同一插件",原实现直调
                // tryLoadNewest(StrategyGateway.status())，而 status() 里的
                // activeDesc 只在 StrategyGateway.reload() 成功路径更新；daemon
                // 绕过 reload() 导致 activeDesc 永远是 "default(内置)"，
                // tryLoadNewest 每次判定"未加载同文件"→ 新建 URLClassLoader +
                // 实例化 + 覆盖安装同一插件，旧 loader 关闭，日志刷屏 + CPU 空转。
                // 统一走 reload()：内部用 activeDesc 判重，无新插件时返回 null 不更新。
                StrategyGateway.reload();
            } catch (Throwable ignored) {
                // 后台守护失败静默,不干扰游戏主流程
            }
        }
    }
}

// ==================== [merged] StrategyLoader.java ====================
/* v1.0.8.6: 策略插件加载器,扫描 hotload 目录下的 strategy-<ver>.jar， */
final class StrategyLoader {

    /** 插件 jar 命名：strategy-1.0.jar / strategy-2.1.0.jar 等 */
    private static final Pattern JAR = Pattern.compile("^strategy-(.+)\\.jar$", Pattern.CASE_INSENSITIVE);
    /** 插件固定入口类名（插件 jar 内必须存在；可由用户改名，但需同步改本常量） */
    private static final String IMPL_CLASS = "com.twinproxypatch.hotreload.StrategyImpl";

    private static volatile URLClassLoader currentPluginLoader;
    /** 最近一次加载失败原因，供网关面板展示（成功时清空） */
    private static volatile String lastError;

    public static String lastError() {
        return lastError;
    }

    private StrategyLoader() {
    }

    /** hotload 目录：与统一 TwinProxy.json 同目录下的 hotload\ */
    public static Path hotloadDir() {
        Path cf = PatchConfig.configFile();
        if (cf == null || cf.getParent() == null) {
            return null;
        }
        return cf.getParent().resolve("hotload");
    }

    /* 尝试加载版本最高的插件。currentDesc 为当前策略描述： */
    public static synchronized String tryLoadNewest(String currentDesc) {
        Path dir = hotloadDir();
        if (dir == null) {
            return null;
        }
        File[] jars = dir.toFile().listFiles((d, n) -> JAR.matcher(n).matches());
        if (jars == null || jars.length == 0) {
            return null;
        }
        File best = null;
        String bestVer = null;
        for (File j : jars) {
            Matcher m = JAR.matcher(j.getName());
            if (m.matches()) {
                String v = m.group(1);
                if (best == null || compareVersion(v, bestVer) > 0) {
                    best = j;
                    bestVer = v;
                }
            }
        }
        if (best == null) {
            return null;
        }
        String desc = "strategy-" + bestVer + " (" + best.getName() + ")@" + best.lastModified();
        // 同名 jar 覆盖后 dirStamp 能发现变化并走到这里，若只比文件名会被误判成
        // 已加载直接跳过，热插拔等于半残。带上修改时间一起比。
        if (currentDesc != null && desc.equals(currentDesc)) {
            return null;
        }
        URLClassLoader old = currentPluginLoader;
        URLClassLoader nl = null;
        try {
            nl = new URLClassLoader(new URL[]{best.toURI().toURL()},
                    StrategyLoader.class.getClassLoader());
            Class<?> c = Class.forName(IMPL_CLASS, true, nl);
            Object inst = c.getDeclaredConstructor().newInstance();
            if (!(inst instanceof PatchStrategy)) {
                throw new IllegalStateException(IMPL_CLASS + " 未实现 PatchStrategy");
            }
            StrategyGateway.install((PatchStrategy) inst);
            currentPluginLoader = nl;
            if (old != null) {
                try {
                    old.close();
                } catch (Throwable ignored) {
                    // 旧 loader 关闭失败不影响新策略生效
                }
            }
            PatchLog.info("hotreload: 插件已加载 " + desc);
            lastError = null;
            return desc;
        } catch (Throwable t) {
            PatchLog.warn("hotreload: 插件加载失败(" + best.getName() + "): " + t);
            // 记下来，否则网关只能看到"没新 jar"，分不清是没东西还是加载失败
            lastError = best.getName() + ": " + t;
            if (nl != null) {
                try {
                    nl.close();
                } catch (Throwable ignored) {
                    // 关闭失败静默
                }
            }
            return null;
        }
    }

    /** 语义版本比较：strategy-1.0 < strategy-1.1 < strategy-2.0（支持 - 和 . 分段） */
    public static int compareVersion(String a, String b) {
        String[] as = a.split("[._-]");
        String[] bs = b.split("[._-]");
        int n = Math.max(as.length, bs.length);
        for (int i = 0; i < n; i++) {
            int x = i < as.length ? parseNum(as[i]) : 0;
            int y = i < bs.length ? parseNum(bs[i]) : 0;
            if (x != y) {
                return Integer.compare(x, y);
            }
        }
        return 0;
    }

    private static int parseNum(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return 0;
        }
    }
}
