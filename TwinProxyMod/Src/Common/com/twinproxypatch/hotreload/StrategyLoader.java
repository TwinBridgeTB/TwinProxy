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
