package com.twinproxypatch.hotreload;

import com.twinproxypatch.PatchLog;

/* v1.0.8.6: 策略网关,所有决策点经此转发到当前活动策略。 */
public final class StrategyGateway {

    private static volatile PatchStrategy active = new DefaultStrategy();
    private static volatile String activeDesc = "default(内置)";
    private static volatile String lastError = null;

    private StrategyGateway() {
    }

    /** 当前活动策略（高频调用路径，保持轻量） */
    public static PatchStrategy active() {
        return active;
    }

    /** 状态描述（日志/诊断展示）：策略来源 + 上次重载失败原因（如有） */
    public static String status() {
        String base = activeDesc;
        if (lastError != null) {
            base += " [上次重载失败: " + lastError + "]";
        }
        return base;
    }

    /** 内部安装（StrategyLoader 专用） */
    static void install(PatchStrategy s) {
        if (s != null) {
            active = s;
        }
    }

    /* 手动触发热重载：扫描 hotload 目录，加载版本最高的插件；失败保持当前策略。 */
    public static synchronized String reload() {
        try {
            String r = StrategyLoader.tryLoadNewest(activeDesc);
            if (r != null) {
                activeDesc = r;
                lastError = null;
                PatchLog.info("hotreload: 策略已更新 -> " + r);
            } else {
                // 加载失败和"没有更新"都返回 null，靠 loader 回报区分
                String le = StrategyLoader.lastError();
                if (le != null) {
                    lastError = le;
                }
            }
            return status();
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            PatchLog.warn("hotreload: 重载失败(保持当前策略): " + t);
            return status();
        }
    }

    /** 启动后台热重载守护（幂等，由 Hook.initOnce 调用一次） */
    public static void ensureStarted() {
        HotReloadDaemon.start();
    }
}
