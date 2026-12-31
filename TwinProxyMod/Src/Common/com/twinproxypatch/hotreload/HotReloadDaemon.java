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

