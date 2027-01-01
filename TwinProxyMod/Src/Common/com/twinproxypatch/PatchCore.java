package com.twinproxypatch;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/* 补丁核心状态与逻辑（静态单例）： */
public final class PatchCore {

    // ---- 常量 ----
    private static final int MAX_RENDER_TASKS = 100;  // 防止队列无限增长导致 OOM
    private static final int DEFAULT_TOAST_EVERY = 5;  // 默认每 N 次跳过失误弹一次 Toast
    private static final String TAG_DIAG = "【诊断】";
    private static final String TAG_TOLERANCE = "【容错】";
    private static final String TAG_DISCONNECT = "【断线】";
    private static final String TAG_RECONNECT = "【重连】";
    /** 网易 A 端（1.21.8）协议名：ViaFabricPlus 目标协议必须与之一致，否则连不上 */
    public static final String EXPECTED_PROTOCOL = "1.21.8";

    // v1.1.7.2: 单人/多人模式,配置阶段 mc.getCurrentServer() 仍为 null，
    // 旧判定把多人连接误判成单人，导致注册表容错整段被跳过(导致 0/0)。
    // 由配置阶段 listener 的 serverInfo（class_642）是否为 null 判定后写入。
    private static volatile int SERVER_MODE = -1;   // -1 未知 / 0 多人 / 1 单人
    // Via 初始化是异步的：入口时设置会失败，用每帧钩子重试到成功
    private static volatile boolean VIA_TARGET_DONE = false;
    private static volatile boolean VIA_FAIL_LOGGED = false;  // v1.2.3.1：失败只记一次，防刷屏
    private static int VIA_RETRY_LEFT = 200;   // 每 20 tick 重试一次 → 约 60 秒窗口
    private static int VIA_TICK_COUNTER = 0;

    // ---- 容错计数 ----
    private static final AtomicInteger REGISTRY_OK = new AtomicInteger();
    private static final AtomicInteger TAG_OK = new AtomicInteger();
    private static final AtomicInteger REGISTRY_SKIPS = new AtomicInteger();
    private static final AtomicInteger TAG_SKIPS = new AtomicInteger();
    private static final Map<String, AtomicInteger> SKIP_REASONS = new ConcurrentHashMap<>();
    private static final AtomicInteger SKIP_TOAST_COUNT = new AtomicInteger();
    // v1.3.7.0: A→B 实体元数据索引代差不符、被丢掉的条目数（由 Patch 侧 EntityMetaHandle 累加）
    public static final AtomicInteger ENTITY_META_SKIPPED = new AtomicInteger();
    // L1 (v1.3.0): 记录被容错跳过的注册表名，便于确认游戏内缺失的数据域
    private static final Set<String> MISSING_REGISTRIES = ConcurrentHashMap.newKeySet();

    // ---- 渲染线程任务队列 ----
    private static final ConcurrentLinkedQueue<Runnable> RENDER_TASKS = new ConcurrentLinkedQueue<>();
    // v1.3.3.2: ConcurrentLinkedQueue.size() 要遍历整条链，投任务前算一次太亏，改独立计数
    private static final AtomicInteger RENDER_TASKS_N = new AtomicInteger();

    // ---- 重连状态 ----
    private static final AtomicInteger RECONNECT_LEFT = new AtomicInteger(0);
    private static final AtomicInteger TOTAL_RECONNECTS = new AtomicInteger(0);  // v1.4.1 累计重连次数
    private static final AtomicInteger LAST_RECONNECT_DELAY = new AtomicInteger(0);
    private static volatile String LAST_RECONNECT_SERVER = "";
    // 断线屏可能由两个线程同时投递，WeakHashMap 不线程安全，外面套一层同步
    private static final Set<Object> HANDLED_DISCONNECTS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static volatile net.minecraft.class_437 lastDisconnectScreen;
    private static volatile net.minecraft.class_642 lastKnownServer;
    // v1.2.3.4: 一次断线会连出两块断线屏（"连接中断" + "返回到服务器列表"），
    // 且 agent / mod 两套 PatchCore 各有一组静态量，事件会被处理多遍：
    // 重连次数在毫秒内被扣光、两个线程同时排程。这里做三重去重。
    private static final java.util.concurrent.atomic.AtomicBoolean RECONNECT_PENDING =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static volatile long LAST_DISCONNECT_MS = 0L;
    private static final long DISCONNECT_DEDUPE_MS = 3000L;
    // v1.2.3.4: 运行期归属（"mod" / "agent"），只有 mod 侧负责重连，避免两套各连一次
    private static volatile String OWNER = "";
    private static final String PROP_MOD_PRESENT = "twinproxy.mod.present";
    /** v1.2.3.4: 重连代次,用户主动退出/手动连服时自增，正在 sleep 的旧任务作废 */
    private static final AtomicInteger RECONNECT_GEN = new AtomicInteger();
    private static volatile int tickCounter = 0;  // v1.4.1 渲染 tick 计数器（配置热重载节流）

    // ---- 实时连接状态（v1.0.8.4：供控制面板诊断条展示）----
    private static volatile boolean CONNECTED = false;
    private static volatile String LAST_TARGET = "";
    private static final AtomicLong CONNECT_COUNT = new AtomicLong();
    private static final AtomicLong PACKETS_IN = new AtomicLong();
    private static final AtomicLong PACKETS_DROPPED = new AtomicLong();

    private PatchCore() {
    }

    // ================= 配置开关 =================

    public static boolean skipRegistryEnabled() {
        PatchConfig c = PatchConfig.CURRENT;
        return c == null || c.tolerance.skipRegistry;
    }

    public static boolean skipTagsEnabled() {
        PatchConfig c = PatchConfig.CURRENT;
        return c == null || c.tolerance.skipTags;
    }

    public static boolean shouldTranslateKick() {
        PatchConfig c = PatchConfig.CURRENT;
        return c != null && c.chinese.translateKick;
    }

    // ================= 渲染线程调度 =================

    public static void runOnRenderThread(Runnable r) {
        if (r != null) {
            // 队列满了就丢弃旧任务，防止无限增长
            if (RENDER_TASKS_N.get() >= MAX_RENDER_TASKS) {
                if (RENDER_TASKS.poll() != null)
                    RENDER_TASKS_N.decrementAndGet();
            }
            RENDER_TASKS.offer(r);
            RENDER_TASKS_N.incrementAndGet();
        }
    }

    public static void drainRenderTasks() {
        Runnable r;
        while ((r = RENDER_TASKS.poll()) != null) {
            if (RENDER_TASKS_N.decrementAndGet() < 0)   // 并发下可能多扣，兜一下归零
                RENDER_TASKS_N.set(0);
            try {
                r.run();
            } catch (Throwable t) {
                PatchLog.warn("渲染线程任务异常: " + t);
            }
        }
    }

    /* v1.4.1: 渲染 tick 钩子（由 MinecraftMixin / Hook.onTick 每帧调用）。 */
    public static void onRenderTick() {
        tickCounter++;
        if ((tickCounter & 0x1F) == 0) {  // 32 帧 ≈ 1.6 秒，避免频繁 stat 文件
            try {
                PatchConfig.reloadIfChanged();
            } catch (Throwable t) {
                // 热重载失败不打断渲染循环,记录一次便于定位配置问题
                PatchLog.warn("配置热重载异常: " + t);
            }
        }
    }

    /* v1.4.1: 诊断信息快照（供日志/Web 面板/断线界面使用）。 */
    public static String getDiagnostics() {
        PatchConfig c = PatchConfig.CURRENT;
        StringBuilder sb = new StringBuilder(160);
        sb.append("TwinProxyPatch v").append(TwinProxyPatch.VERSION)
                .append(" | injectUptimeSec=").append(injectUptimeSec())
                .append(" | reconnectLeft=").append(RECONNECT_LEFT.get())
                .append(" | totalReconnects=").append(TOTAL_RECONNECTS.get())
                .append(" | registryOk=").append(REGISTRY_OK.get())
                .append(" | registrySkips=").append(REGISTRY_SKIPS.get())
                .append(" | tagOk=").append(TAG_OK.get())
                .append(" | tagSkips=").append(TAG_SKIPS.get());
        if (c != null) {
            sb.append(" | cfg.skipRegistry=").append(c.tolerance.skipRegistry)
                    .append(" | cfg.skipTags=").append(c.tolerance.skipTags)
                    .append(" | cfg.reconnect=").append(c.reconnect.enabled)
                    .append(" | cfg.translateKick=").append(c.chinese.translateKick);
        }
        return sb.toString();
    }

    // ================= 容错事件 =================

    /* 单人/多人判断。 */
    public static boolean isSinglePlayer() {
        int m = SERVER_MODE;
        if (m >= 0) {
            return m == 1;
        }
        try {
            net.minecraft.class_310 mc = net.minecraft.class_310.method_1551();
            return mc != null && mc.method_1558() == null;
        } catch (Throwable t) {
            return false;
        }
    }

    /* 是否已进入世界（区分「主菜单」与「单人世界」）。 */
    public static boolean isInWorld() {
        try {
            net.minecraft.class_310 mc = net.minecraft.class_310.method_1551();
            return mc != null && mc.field_1687 != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 由配置阶段 listener 判定后写入：true=单人世界，false=多人服务器 */
    public static void markServerMode(boolean single) {
        SERVER_MODE = single ? 1 : 0;
    }

    /** 断线时复位，避免状态跨连接残留 */
    public static void resetServerMode() {
        SERVER_MODE = -1;
    }

    /** v1.1.7.2: 配置阶段就记下目标服务器地址（此时 getCurrentServer() 还是 null） */
    public static void noteServerInfo(net.minecraft.class_642 s) {
        try {
            if (s == null) {
                return;
            }
            String addr = s.field_3752 != null ? s.field_3752 : "";
            String name = s.field_3761 != null && !s.field_3761.isEmpty() ? " (" + s.field_3761 + ")" : "";
            if (!addr.isEmpty() || !name.isEmpty()) {
                LAST_TARGET = addr + name;
            }
        } catch (Throwable ignored) {
        }
    }

    /* v1.1.7.2：强制把 ViaFabricPlus 目标协议设成网易端版本。 */
    public static void ensureViaTarget(String protocolName) {
        try {
            Class<?> ptClass = Class.forName("com.viaversion.viafabricplus.protocoltranslator.ProtocolTranslator");
            Object cur = ptClass.getMethod("getTargetVersion").invoke(null);
            String curName = cur != null ? (String) cur.getClass().getMethod("getName").invoke(cur) : "null";
            if (protocolName.equals(curName)) {
                VIA_TARGET_DONE = true;
                PatchLog.info("【Via】目标协议已是 " + protocolName + "，无需设置");
                return;
            }
            Class<?> pvClass = Class.forName("com.viaversion.viaversion.api.protocol.version.ProtocolVersion");
            Object target = pvClass.getMethod("getClosest", String.class).invoke(null, protocolName);
            if (target == null) {
                PatchLog.warn("【Via】找不到协议版本 " + protocolName + "，跳过设置");
                return;
            }
            ptClass.getMethod("setTargetVersion", pvClass).invoke(null, target);
            Object now = ptClass.getMethod("getTargetVersion").invoke(null);
            String nowName = now != null ? (String) now.getClass().getMethod("getName").invoke(now) : protocolName;
            VIA_TARGET_DONE = true;
            PatchLog.info("【Via】目标协议已设为 " + nowName + "（原 " + curName + "）");
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            // v1.2.3.1: 首轮失败只记一次，之后静默重试（旧逻辑每次重试都写一行，
            // ViaFabricPlus 未装时 200 次重试就刷 200 行日志）。
            if (!VIA_FAIL_LOGGED) {
                VIA_FAIL_LOGGED = true;
                PatchLog.warn("【Via】设置目标协议失败（不影响运行，后续静默重试）: " + cause);
            }
        }
    }

    /** v1.1.7.2: 每帧重试,Via 异步初始化完成后才能真正 setTargetVersion */
    public static void tickViaGuard() {
        if (VIA_TARGET_DONE || VIA_RETRY_LEFT <= 0) {
            return;
        }
        VIA_TICK_COUNTER++;
        if (VIA_TICK_COUNTER % 20 != 0) {
            return;
        }
        VIA_RETRY_LEFT--;
        ensureViaTarget(EXPECTED_PROTOCOL);
        if (VIA_RETRY_LEFT == 0 && !VIA_TARGET_DONE) {
            PatchLog.info("【Via】重试窗口结束，目标协议仍未设置（ViaFabricPlus 可能未安装，已静默）");
        }
    }

    // ================= 实时连接状态（供控制面板诊断条） =================

    public static boolean isConnected() {
        return CONNECTED;
    }

    public static String lastTarget() {
        return LAST_TARGET;
    }

    public static long connectCount() {
        return CONNECT_COUNT.get();
    }

    public static long packetsIn() {
        return PACKETS_IN.get();
    }

    public static long packetsDropped() {
        return PACKETS_DROPPED.get();
    }

    /** 服务器→B 端包解码成功计数（Hook.decode 成功路径调用） */
    public static void onPacketDecoded() {
        PACKETS_IN.incrementAndGet();
    }

    /** 被容错吞掉的网易魔改包计数（Hook.decode drop 路径调用） */
    public static void onPacketDropped() {
        PACKETS_DROPPED.incrementAndGet();
    }

    /** 连接成功（配置阶段有数据成功处理）时重置重连次数，并记住服务器数据 */
    public static void onConnected() {
        if (isSinglePlayer()) {
            return;
        }
        PatchConfig c = PatchConfig.CURRENT;
        RECONNECT_LEFT.set(c != null && c.reconnect.enabled ? c.reconnect.attempts : 0);
        CONNECTED = true;
        CONNECT_COUNT.incrementAndGet();
        try {
            net.minecraft.class_310 mc = net.minecraft.class_310.method_1551();
            net.minecraft.class_642 s = mc != null ? mc.method_1558() : null;
            if (s != null) {
                lastKnownServer = s;
                LAST_TARGET = (s.field_3752 != null ? s.field_3752 : "")
                        + (s.field_3761 != null && !s.field_3761.isEmpty() ? " (" + s.field_3761 + ")" : "");
            } else {
                // v1.1.7.2: 配置阶段已由 listener 写入目标地址，这里不要覆盖成"未知服务器"
                if (LAST_TARGET == null || LAST_TARGET.isEmpty() || "未知服务器".equals(LAST_TARGET)) {
                    LAST_TARGET = "未知服务器";
                }
                PatchLog.info("【诊断】onConnected 时 Minecraft.getCurrentServer() 为 null（目标地址取自配置阶段 serverInfo）");
            }
            logViaTarget("连接中");
        } catch (Throwable t) {
            PatchLog.warn("onConnected 处理异常（不影响连接）: " + t);
        }
    }

    /** 连接时记录 ViaFabricPlus 当前目标协议（诊断翻译是否生效） */
    public static void logViaTarget(String phase) {
        String viaInfo = getViaTargetVersion();
        if (viaInfo != null) {
            PatchLog.info("【诊断】ViaFabricPlus 目标协议(" + phase + "): " + viaInfo);
        } else {
            PatchLog.info("【诊断】ViaFabricPlus 目标协议(" + phase + "): 未设置");
        }
    }

    /** 读取 ViaFabricPlus 目标协议版本（返回 "名字 (协议号 XXX)"，失败返回 null） */
    private static String getViaTargetVersion() {
        try {
            Class<?> pt = Class.forName("com.viaversion.viafabricplus.protocoltranslator.ProtocolTranslator");
            java.lang.reflect.Method m = pt.getMethod("getTargetVersion");
            Object v = m.invoke(null);
            if (v != null) {
                java.lang.reflect.Method gn = v.getClass().getMethod("getName");
                java.lang.reflect.Method gv = v.getClass().getMethod("getVersion");
                return gn.invoke(v) + " (协议号 " + gv.invoke(v) + ")";
            }
        } catch (Throwable t) {
            PatchLog.info("【诊断】读取 ViaFabricPlus 目标协议失败: " + t);
        }
        return null;
    }

    public static void onRegistryOk(String registry) {
        REGISTRY_OK.incrementAndGet();
    }

    public static void onTagsOk() {
        TAG_OK.incrementAndGet();
    }

    /** 通用容错跳过处理（合并注册表和标签的重复代码） */
    private static void onSkip(AtomicInteger counter, String label, String detail, Throwable t) {
        counter.incrementAndGet();
        countReason(t);
        PatchConfig c = PatchConfig.CURRENT;
        boolean logDetail = c == null || c.tolerance.logDetails;
        if (logDetail) {
            PatchLog.warn("【容错】跳过" + label + "数据 #" + counter.get()
                    + (detail != null ? " | " + detail : "")
                    + " | 异常=" + describe(t));
        } else {
            PatchLog.warn("【容错】跳过" + label + "数据 #" + counter.get());
        }
        maybeSkipToast("已跳过无法解析的" + label + "数据",
                "第 " + counter.get() + " 次（容错保护，不中断连接）");
    }

    public static void onRegistrySkip(String registry, Throwable t) {
        MISSING_REGISTRIES.add(String.valueOf(registry));
        onSkip(REGISTRY_SKIPS, "注册表", "注册表=" + safe(registry), t);
        diagStack("reg", String.valueOf(registry), t);
    }

    public static void onTagSkip(Throwable t) {
        onSkip(TAG_SKIPS, "标签(tag)", null, t);
        diagStack("tag", "-", t);
    }

    /* 诊断（临时）：注册表/标签被跳过时，class_2987 没有 message，日志里只有类名， */
    private static final java.util.concurrent.atomic.AtomicInteger DIAG_STACK_N =
            new java.util.concurrent.atomic.AtomicInteger();

    private static void diagStack(String label, String key, Throwable t) {
        if (t == null) return;
        int n = DIAG_STACK_N.incrementAndGet();
        if (n > 4) return;
        try {
            java.io.File dir = new java.io.File("logs/twinproxy_diag");
            dir.mkdirs();
            java.io.StringWriter sw = new java.io.StringWriter();
            // v1.1.7.4: ReportedException 外壳自身栈为空（fillInStackTrace 被 override），
            // 必须把 cause 的栈也打出来，否则文件里只有一行类名。
            sw.write(describe(t));
            sw.write("\n");
            java.util.Set<Throwable> seen = new java.util.HashSet<Throwable>();
            for (Throwable cur = t; cur != null && seen.add(cur); cur = cur.getCause()) {
                if (cur != t) {
                    sw.write("\n[cause] " + cur.getClass().getName() + "\n");
                }
                cur.printStackTrace(new java.io.PrintWriter(sw, true));
                sw.write("\n");
            }
            java.io.FileWriter w = new java.io.FileWriter(
                    new java.io.File(dir, "skip_" + n + "_" + label + ".txt"), false);
            try {
                w.write("label=" + label + "\nkey=" + key
                        + "\nthread=" + Thread.currentThread().getName()
                        + "\n\n" + sw.toString());
            } finally {
                w.close();
            }
            PatchLog.warn("[diag] 栈已写入 logs/twinproxy_diag/skip_" + n + "_" + label + ".txt");
        } catch (Throwable x) {
            PatchLog.warn("[diag] 栈写入失败: " + x);
        }
    }

    private static void countReason(Throwable t) {
        if (t == null) {
            return;
        }
        String key = t.getClass().getSimpleName();
        SKIP_REASONS.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
    }

    private static String describe(Throwable t) {
        if (t == null) {
            return "null";
        }
        // v1.1.7.4: class_2987 是 ReportedException（单例、fillInStackTrace 被清空），
        // 真实原因只在 getCause() 里。以前只打外壳类名，等于什么都没说。
        StringBuilder sb = new StringBuilder();
        java.util.Set<Throwable> seen = new java.util.HashSet<Throwable>();
        for (Throwable cur = t; cur != null && seen.add(cur); cur = cur.getCause()) {
            if (sb.length() > 0) sb.append("  <-  ");
            String m = cur.getMessage();
            sb.append(cur.getClass().getName());
            if (m != null && !m.isEmpty()) sb.append(": ").append(m);
        }
        return sb.toString();
    }

    private static void maybeSkipToast(String title, String desc) {
        PatchConfig c = PatchConfig.CURRENT;
        if (c == null || !c.chinese.translateToast) {
            return;
        }
        int every = c.tolerance.toastEvery > 0 ? c.tolerance.toastEvery : DEFAULT_TOAST_EVERY;
        int n = SKIP_TOAST_COUNT.incrementAndGet();
        if (n % every == 1) {
            showToast(title, desc);
        }
    }

    // ================= 中文 Toast =================

    public static void showToast(String title, String desc) {
        // v1.2.3.3: Toast 内部要摸 TextRenderer/RenderSystem，必须在渲染线程执行。
        // 原实现被 Netty IO 线程（onRegistrySkip/onTagSkip）直接调用，每次都抛
        // "Rendsersystem called from wrong thread"，等于中文提示 100% 弹不出来。
        // 这里统一转投渲染任务队列，由 MinecraftMixin / Hook 每帧 drainRenderTasks 消费。
        final String t0 = title;
        final String d0 = desc;
        runOnRenderThread(() -> showToastNow(t0, d0));
    }

    private static void showToastNow(String title, String desc) {
        try {
            net.minecraft.class_310 mc = net.minecraft.class_310.method_1551();
            if (mc == null) {
                return;
            }
            net.minecraft.class_2561 t = net.minecraft.class_2561.method_43470(title == null ? "" : title);
            net.minecraft.class_2561 d = net.minecraft.class_2561.method_43470(desc == null ? "" : desc);
            net.minecraft.class_370.method_27024(
                    mc.method_1566(), net.minecraft.class_370.class_9037.field_47588, t, d);
        } catch (Throwable t) {
            // Toast 失败不影响主流程，但记录一次便于发现渲染线程被占用等问题
            PatchLog.warn("Toast 显示失败: " + t);
        }
    }

    // ================= 断线处理 =================

    /** 由 DisconnectedScreen 各构造器在 RETURN 处调用（WeakHashMap 防 this() 委托重复触发） */
    public static void onDisconnected(net.minecraft.class_419 screen,
                                      net.minecraft.class_2561 title,
                                      net.minecraft.class_2561 reason) {
        if (!HANDLED_DISCONNECTS.add(screen)) {
            return;
        }
        CONNECTED = false;
        resetServerMode();   // v1.1.7.2: 断线复位单人/多人标记，避免跨连接残留
        lastDisconnectScreen = screen;
        String rt = reason != null ? reason.getString() : "null";
        String tt = title != null ? title.getString() : "";
        long now = System.currentTimeMillis();
        boolean dup = now - LAST_DISCONNECT_MS < DISCONNECT_DEDUPE_MS;
        LAST_DISCONNECT_MS = now;
        if (!dup) {
            PatchLog.warn("【断线】标题=" + safe(tt) + " | 原因=" + safe(rt)
                    + " | 中文翻译=" + safe(Translation.translateKick(rt)));
            // v1.1.1.0: 断线定位,输出退出前最后收到的包 + 最近解码失败包（名字 + ID）
            ExitPacketTracker.dumpToLog();
            PatchLog.warn("【容错汇总】注册表: 成功 " + REGISTRY_OK.get() + " / 跳过 " + REGISTRY_SKIPS.get()
                    + " | 标签: 成功 " + TAG_OK.get() + " / 跳过 " + TAG_SKIPS.get()
                    + (ENTITY_META_SKIPPED.get() > 0
                        ? " | 实体元数据: 丢弃 " + ENTITY_META_SKIPPED.get() + " 条类型不符"
                        : "")
                    + (SKIP_REASONS.isEmpty() ? "" : " | 异常分布=" + SKIP_REASONS));
            if (!MISSING_REGISTRIES.isEmpty()) {
                PatchLog.warn("【容错汇总】被跳过注册表（B 端缺失这些数据域）: " + MISSING_REGISTRIES);
            }
        }
        if (isUserExit(rt)) {
            // 用户自己退回服务器列表：撤销已排程的重连，不再重连
            cancelPendingReconnect("用户已退出到服务器列表，取消自动重连");
            return;
        }
        scheduleReconnect(tt);
    }

    /** v1.2.3.4: 用户主动退出的断线原因（不是网络掉线，不该自动重连） */
    private static boolean isUserExit(String reason) {
        if (reason == null || reason.isEmpty()) {
            return false;
        }
        String r = reason.toLowerCase(java.util.Locale.ROOT);
        // v1.3.3.2: 原来还认"已断开连接"，但服务器踢人/超时断线的中文提示也是这句，
        // 命中就把排队中的重连撤销掉，等于自动重连大概率不触发。只认明确的"退回列表"语义。
        return r.contains("返回到服务器列表")
                || r.contains("return to server list")
                || r.contains("returntoserverlist")
                || r.contains("disconnect.return");
    }

    /** v1.2.3.4: 作废已排程的重连（还在 sleep 的线程醒来后直接返回） */
    private static void cancelPendingReconnect(String why) {
        if (RECONNECT_PENDING.compareAndSet(true, false)) {
            RECONNECT_GEN.incrementAndGet();
            RECONNECT_LEFT.incrementAndGet();   // 归还被预扣的次数
            PatchLog.info("【重连】" + safe(why));
        }
    }

    /** 把断线界面主文字换成中文（field_44551=原因；field_22785=Screen.title） */
    public static void replaceScreenText(net.minecraft.class_419 screen, String zh) {
        if (screen == null || zh == null) {
            return;
        }
        try {
            java.lang.reflect.Field f = net.minecraft.class_419.class.getDeclaredField("field_44551");
            f.setAccessible(true);
            f.set(screen, net.minecraft.class_2561.method_43470(zh));
            try {
                java.lang.reflect.Field t = net.minecraft.class_437.class.getDeclaredField("field_22785");
                t.setAccessible(true);
                t.set(screen, net.minecraft.class_2561.method_43470("连接中断 - " + zh));
            } catch (Throwable ignoredTitle) {
            }
        } catch (Throwable e) {
            PatchLog.warn("替换断线原因文本失败（保留原文）: " + e);
        }
    }

    // ================= 断线自动重连 =================

    private static void scheduleReconnect(String titleText) {
        PatchConfig c = PatchConfig.CURRENT;
        if (c == null || !c.reconnect.enabled) {
            return;
        }
        // v1.2.3.4: agent 那套 PatchCore 在 mod 也在时不管重连（否则两套各连一次、各扣一次次数）
        if ("agent".equals(OWNER) && modPresent()) {
            return;
        }
        net.minecraft.class_310 mc = net.minecraft.class_310.method_1551();
        net.minecraft.class_642 server = mc != null ? mc.method_1558() : null;
        if (server == null) {
            server = lastKnownServer;
        }
        if (server == null) {
            PatchLog.info("【重连】未记录上次服务器数据，跳过自动重连");
            return;
        }
        // v1.2.3.4: 连接阶段 getCurrentServer() 常为 null，lastKnownServer 一直是 null，
        // 导致 doReconnect 拿 currentServer 与 null 比较必然判"用户手动连了别的服"而取消。
        // 这里补记，后续按地址比对。
        if (lastKnownServer == null) {
            lastKnownServer = server;
        }
        int left = RECONNECT_LEFT.get();
        if (left <= 0) {
            PatchLog.warn("【重连】已达最大重连次数，停止自动重连");
            return;
        }
        // v1.2.3.4: 已有重连在排程就不再排（一块断线屏会连出多个事件）
        if (!RECONNECT_PENDING.compareAndSet(false, true)) {
            PatchLog.info("【重连】已有重连在排程，忽略重复断线事件");
            return;
        }
        int delay = c.reconnect.delaySeconds > 0 ? c.reconnect.delaySeconds : 10;
        RECONNECT_LEFT.decrementAndGet();
        final int gen = RECONNECT_GEN.get();
        String name = server.field_3752;
        String ip = server.field_3761;
        PatchLog.info("【重连】" + delay + " 秒后自动重连 " + safe(name)
                + " (" + safe(ip) + ")，剩余尝试次数 " + Math.max(0, RECONNECT_LEFT.get()));
        showToast("断线自动重连", delay + " 秒后重新连接 " + safe(name)
                + "（剩余 " + Math.max(0, RECONNECT_LEFT.get()) + " 次）");
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(delay * 1000L);
            } catch (InterruptedException ignored) {
                return;
            }
            // v1.2.3.4: 期间用户自己退回列表/连了别的服 → 代次变了，作废
            runOnRenderThread(() -> {
                if (RECONNECT_GEN.get() == gen) {
                    doReconnect();
                }
            });
        }, "TwinProxyReconnect");
        t.setDaemon(true);
        t.start();
    }

    private static void doReconnect() {
        RECONNECT_PENDING.set(false);
        try {
            net.minecraft.class_310 mc = net.minecraft.class_310.method_1551();
            if (mc == null) {
                return;
            }
            // 检查：如果用户已经手动连接了其他服务器（不是 lastKnownServer），就取消重连
            // v1.2.3.4: 改为按地址比对,原来用 equals，ServerInfo 不是按值比较，
            // 且 lastKnownServer 可能为 null，等于每次都会误判成"用户连了别的服"。
            net.minecraft.class_642 currentServer = mc.method_1558();
            if (currentServer != null && lastKnownServer != null && !sameServer(currentServer, lastKnownServer)) {
                RECONNECT_LEFT.incrementAndGet();
                RECONNECT_GEN.incrementAndGet();
                PatchLog.info("【重连】用户已手动连接其他服务器（"
                        + safe(currentServer.field_3761) + "），取消自动重连");
                return;
            }
            net.minecraft.class_642 server = currentServer != null ? currentServer : lastKnownServer;
            if (server == null) {
                PatchLog.warn("【重连】执行时已无服务器数据，取消自动重连");
                return;
            }
            String ip = server.field_3761;
            if (ip == null || ip.isEmpty()) {
                PatchLog.warn("【重连】服务器地址为空，取消自动重连");
                return;
            }
            net.minecraft.class_437 parent = lastDisconnectScreen;
            lastDisconnectScreen = null;
            // v1.0.8.1: parent 防御,极端场景（未经过 DisconnectedScreen 的断线路径）可能为 null。
            // 原版 ConnectScreen 构造器只做 this.parent = parent 赋值，null 表示重连成功后返回主菜单，合法。
            if (parent == null) {
                PatchLog.warn("【重连】断线界面引用已失效（parent=null），重连成功后将返回主菜单");
            }
            net.minecraft.class_639 addr = net.minecraft.class_639.method_2950(ip);
            net.minecraft.class_412.method_36877(parent, mc, addr, server, false, null);
            TOTAL_RECONNECTS.incrementAndGet();
            LAST_RECONNECT_DELAY.set(PatchConfig.CURRENT != null ? PatchConfig.CURRENT.reconnect.delaySeconds : 10);
            LAST_RECONNECT_SERVER = String.valueOf(server.field_3752);
            PatchLog.info("【重连】已发起连接: " + safe(server.field_3752) + " (" + safe(ip) + ") 累计重连=" + TOTAL_RECONNECTS.get());
            showToast("正在重新连接", safe(server.field_3752) + " ...");
        } catch (Throwable t) {
            PatchLog.warn("【重连】发起连接失败: " + describe(t));
        }
    }

    // ---- v1.2.3.4: 双副本（Fabric mod / Java agent）协调 ----

    /** 标记这份 PatchCore 属于哪一侧：mod 入口传 "mod"，agent premain 传 "agent" */
    public static void setOwner(String owner) {
        OWNER = owner == null ? "" : owner;
    }

    /** Fabric mod 入口调用：告诉 agent 那套 PatchCore“mod 在，重连/界面交给我” */
    public static void markModPresent() {
        try {
            System.setProperty(PROP_MOD_PRESENT, "1");
        } catch (Throwable ignored) {
        }
    }

    private static boolean modPresent() {
        try {
            return "1".equals(System.getProperty(PROP_MOD_PRESENT));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 按地址判断是不是同一台服务器（ServerInfo 不是按值比较，不能直接 equals） */
    private static boolean sameServer(net.minecraft.class_642 a, net.minecraft.class_642 b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        String aa = a.field_3761 == null ? "" : a.field_3761.trim();
        String bb = b.field_3761 == null ? "" : b.field_3761.trim();
        if (!aa.isEmpty() && !bb.isEmpty()) {
            return aa.equalsIgnoreCase(bb);
        }
        String an = a.field_3752 == null ? "" : a.field_3752;
        String bn = b.field_3752 == null ? "" : b.field_3752;
        return !an.isEmpty() && an.equals(bn);
    }

    // ================= 协议信息 =================

    public static void logProtocolInfo() {
        try {
            int nativeProto = net.minecraft.class_155.method_31372();
            PatchLog.info("客户端原始协议版本: " + nativeProto);
        } catch (Throwable t) {
            PatchLog.info("读取协议版本失败: " + t);
        }
        try {
            net.fabricmc.loader.api.FabricLoader fl = net.fabricmc.loader.api.FabricLoader.getInstance();
            java.util.Optional<net.fabricmc.loader.api.ModContainer> oc = fl.getModContainer("viafabricplus");
            if (oc.isPresent()) {
                PatchLog.info("ViaFabricPlus 版本: " + oc.get().getMetadata().getVersion());
            } else {
                PatchLog.info("ViaFabricPlus: 未安装（协议翻译将不可用）");
            }
        } catch (Throwable t) {
            PatchLog.info("ViaFabricPlus 查询失败: " + t);
        }
        String viaInfo = getViaTargetVersion();
        if (viaInfo != null) {
            PatchLog.info("ViaFabricPlus 目标协议: " + viaInfo);
        } else {
            PatchLog.info("ViaFabricPlus 目标协议: 未设置（可能使用自动检测）");
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    /** v1.5.0: Agent 热注入时长（反射获取,Fabric Mod 版无 agent 类时返回 0） */
    private static long injectUptimeSec() {
        try {
            Class<?> a = Class.forName("com.twinproxypatch.agent.TwinPatchAgent");
            java.lang.reflect.Method m = a.getMethod("uptimeMillis");
            return ((Number) m.invoke(null)).longValue() / 1000L;
        } catch (Throwable t) {
            return 0;
        }
    }
}
