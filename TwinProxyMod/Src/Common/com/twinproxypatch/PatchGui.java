package com.twinproxypatch;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;

/* TwinProxy 控制面板（Swing 独立窗口，不依赖 MC 渲染）。 */
public final class PatchGui {

    // v1.2.5.3: 原 static 块在这里就调 pickChineseFont() -> GraphicsEnvironment.getLocalGraphicsEnvironment()，
    // 类一加载就把 AWT 初始化掉；此时 MC Main.<clinit> 已把 java.awt.headless 设成 true，
    // headless 状态被锁死，之后 open() 里再 setProperty("false") 无效，Swing 必抛 HeadlessException。
    // 改为懒加载：只在真正建窗之前（buildWindow 首行）执行一次。
    private static volatile boolean fontsReady = false;

    /** v1.2.5.3: sun.misc.Unsafe 实例，仅用于强制重置 GraphicsEnvironment.headless（Mixin 的兜底） */
    private static final Object UNSAFE = loadUnsafe();

    private static Object loadUnsafe() {
        try {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            return uf.get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void ensureFonts() {
        if (fontsReady) {
            return;
        }
        fontsReady = true;
        try {
            Font f = pickChineseFont(Font.PLAIN, 12);
            // 遍历全部 UI 默认键，把 Font 类默认值统一替换为中文可用字体
            for (java.util.Enumeration<Object> e = UIManager.getDefaults().keys(); e.hasMoreElements(); ) {
                Object k = e.nextElement();
                Object v = UIManager.get(k);
                if (v instanceof Font) {
                    UIManager.put(k, f);
                }
            }
        } catch (Throwable ignored) {
            // UI 默认字体设置失败不影响后续显式 setFont
        }
    }

    /** 选择当前 JVM 实际注册的中文字体；找不到才退回逻辑字体 Dialog */
    private static Font pickChineseFont(int style, int size) {
        try {
            Set<String> avail = new HashSet<>(Arrays.asList(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            for (String n : new String[]{"Microsoft YaHei", "微软雅黑", "SimSun", "宋体",
                    "Noto Sans CJK SC", "WenQuanYi Micro Hei"}) {
                if (avail.contains(n)) {
                    return new Font(n, style, size);
                }
            }
        } catch (Throwable ignored) {
            // 字体枚举失败 → 退回逻辑字体
        }
        return new Font(Font.DIALOG, style, size);
    }

    /** v1.0.8.6: 组件统一取中文可用字体（替代硬编码 "Microsoft YaHei" / "Consolas"） */
    private static Font zhFont(int style, int size) {
        return pickChineseFont(style, size);
    }

    private static JFrame window;
    // v1.0.8.5: Agent premain 阶段 MC 类库未加载，直接 open() 会 NoClassDefFoundError(class_2561)。
    // premain 只置 pending 标记，等 Minecraft 主类(class_310)被 AgentTransformer 变换时再真正打开。
    private static volatile boolean pendingOpen = false;
    /** v1.2.3.3: 过早建窗失败（NoClassDefFoundError class_437）后的重试计数，上限 20 帧 */
    private static final java.util.concurrent.atomic.AtomicInteger OPEN_RETRY =
            new java.util.concurrent.atomic.AtomicInteger();

    private PatchGui() {
    }

    /** Agent premain 使用：标记"游戏类加载后自动打开"（幂等，不会弹坏窗口） */
    public static void markPendingOpen() {
        pendingOpen = true;
    }

    /** AgentTransformer 变换到 Minecraft 主类后调用；未标记则跳过（Fabric 版走 onInitializeClient 直接 open） */
    public static void openIfPending() {
        if (!pendingOpen) {
            return;
        }
        pendingOpen = false;
        // v1.2.3.3: 这里是从 AgentTransformer 变换 class_310 的回调里进来的，此时
        // Screen(class_437) 等 MC 类还没能链接，直接建窗必抛 NoClassDefFoundError
        // （日志里那条 12:10:47「控制面板打开失败」就是它）。改投渲染线程队列，
        // 等客户端真正跑起来再建窗。
        com.twinproxypatch.PatchCore.runOnRenderThread(PatchGui::open);
    }

    /** 打开控制面板（线程安全；已打开则置前）。 */
    public static void open() {
        // v1.2.5.3: headless 根治。Minecraft 的 Main.<clinit> 会把 java.awt.headless 设成 true
        // （见 McHeadlessMixin 注释），这里做兜底：改属性 + 用 Unsafe 重置已缓存的 headless。
        forceHeadlessOff();
        SwingUtilities.invokeLater(() -> {
            try {
                if (window != null && window.isDisplayable()) {
                    // v1.1.4.1: 旧窗口可能还停在屏幕外（v1.1.3.3 的 -32000 位置），先拉回可视区
                    ensureVisible(window);
                    window.setVisible(true);
                    window.toFront();
                    return;
                }
                buildWindow();
            } catch (Throwable t) {
                // v1.2.3.3: 类还没链接好（class_437/class_2561 未就绪）就先重排队，
                // 最多 20 帧；真失败才写告警，避免一次时序问题刷成"功能坏了"。
                if ((t instanceof NoClassDefFoundError || t instanceof ClassNotFoundException)
                        && OPEN_RETRY.incrementAndGet() <= 20) {
                    com.twinproxypatch.PatchCore.runOnRenderThread(PatchGui::open);
                    return;
                }
                PatchLog.warn("【GUI】控制面板打开失败: " + t);
            }
        });
    }


    /* v1.2.5.3: 把 AWT 的 headless 状态强制拉回 false。 */
    private static void forceHeadlessOff() {
        try {
            System.setProperty("java.awt.headless", "false");
        } catch (Throwable t) {
            PatchLog.warn("设置 headless=false 失败: " + t);
        }
        try {
            Object u = UNSAFE;
            if (u != null) {
                Class<?> ge = Class.forName("java.awt.GraphicsEnvironment");
                java.lang.reflect.Field f = ge.getDeclaredField("headless");
                java.lang.reflect.Method sfb = u.getClass().getMethod("staticFieldBase", java.lang.reflect.Field.class);
                java.lang.reflect.Method sfo = u.getClass().getMethod("staticFieldOffset", java.lang.reflect.Field.class);
                java.lang.reflect.Method pb = u.getClass().getMethod("putBoolean", Object.class, long.class, boolean.class);
                Object base = sfb.invoke(u, f);
                long off = (Long) sfo.invoke(u, f);
                pb.invoke(u, base, off, false);
            }
        } catch (Throwable ignored) {
            // Unsafe 不可用就只靠属性（Mixin 正常生效时已足够）
        }
        try {
            PatchLog.info("【GUI】headless 诊断: prop=" + System.getProperty("java.awt.headless")
                    + " isHeadless=" + GraphicsEnvironment.isHeadless());
        } catch (Throwable ignored) {
        }
    }

    /** v1.1.4.1: 窗口若不在可视区（回想 v1.1.3.3 的屏幕外位置），拉回屏幕中央 */
    private static void ensureVisible(JFrame w) {
        try {
            java.awt.Rectangle vb = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            if (w.getX() < vb.x || w.getY() < vb.y
                    || w.getX() > vb.x + vb.width - 120
                    || w.getY() > vb.y + vb.height - 120) {
                w.setLocationRelativeTo(null);
            }
        } catch (Throwable ignored) {
            // 取屏幕边界失败就保持原位置
        }
    }

    private static void buildWindow() {
        ensureFonts();
        window = new JFrame("TwinProxy 控制面板");
        window.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        window.setSize(860, 640);
        window.setMinimumSize(new Dimension(640, 480));

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        window.setContentPane(root);

        // ---- 顶部诊断条（实时刷新） + 一键 Jar 诊断 ----
        JPanel topBar = new JPanel(new BorderLayout(8, 0));
        diagLabel = new JLabel();
        diagLabel.setFont(zhFont(Font.PLAIN, 12));
        topBar.add(diagLabel, BorderLayout.CENTER);
        JButton diagBtn = new JButton("生成诊断报告");
        diagBtn.setFont(zhFont(Font.PLAIN, 12));
        diagBtn.setToolTipText("检查 agent/mod 是否混版、LogTexts 能否调用、Via 目标与连接状态");
        diagBtn.addActionListener(e -> runDiagReport());
        topBar.add(diagBtn, BorderLayout.EAST);
        root.add(topBar, BorderLayout.NORTH);
        refreshDiag();

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("功能开关", buildToggles());
        root.add(tabs, BorderLayout.CENTER);

        window.addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent e) {
                startRefresh();
            }

            @Override
            public void windowClosed(WindowEvent e) {
                stopRefresh();
                window = null;
            }
        });
        // v1.1.4.1: 面板必须能看见,v1.1.3.3 为了不挡游戏画面把窗口挪到 (-32000,-32000)，
        // 结果点任务栏也唤不回（窗口位置不变，仍在屏幕外），用户看到的就是"空白、点不出来"。
        // 改为默认居中显示；不想挡游戏就自己拖走或最小化。
        window.setVisible(true);
        window.setLocationRelativeTo(null);
        // v1.1.4.8: 面板与游戏同进程，任务栏只有一个 java 图标，点它只激活游戏主窗口，
        // 面板作为次级窗口无法被任务栏/Alt+Tab 唤起,这是"点了不显示"的机制性原因。
        // 又实测：系统里存在全屏/近全屏游戏窗口时，Windows 会自动把常驻 TOPMOST 的普通窗口
        // 最小化到 (-32000,-32000)（v1.1.4.7 常驻置顶 3 秒后即被挪走），所以不能常驻置顶。
        // 折中：打开瞬间置顶 3 秒抢一次前台，随后撤销置顶；不长期遮挡游戏。
        try {
            window.setAlwaysOnTop(true);
            window.toFront();
            window.requestFocus();
            javax.swing.Timer topTimer = new javax.swing.Timer(3000, ev -> {
                try {
                    window.setAlwaysOnTop(false);
                } catch (Throwable ignored) {
                }
            });
            topTimer.setRepeats(false);
            topTimer.start();
        } catch (Throwable ignored) {
            // 置顶失败也仍然显示，只是可能被游戏盖住
        }
        PatchLog.info("【GUI】控制面板已打开（v" + TwinProxyPatch.runtimeVersion() + "）");
    }

    private static JLabel diagLabel;
    private static javax.swing.Timer diagTimer;

    /** v1.2.2.0: 一键 Jar 诊断 , 报告落盘，弹窗给结论与路径 */
    private static void runDiagReport() {
        try {
            String path = PatchDiag.run();
            String verdict = PatchDiag.lastVerdict();
            String msg;
            if ("FAIL".equals(verdict)) {
                msg = "结论：FAIL , 有阻断项，进服会崩或连不上";
            } else if ("WARN".equals(verdict)) {
                msg = "结论：WARN , 能跑，但有需要留意的地方";
            } else {
                msg = "结论：PASS , jar 一致、LogTexts 可用、连接正常";
            }
            msg += "\n\n" + (path.isEmpty()
                    ? "报告写入失败，详见日志：" + PatchLog.logFilePath()
                    : "报告已保存：\n" + path);
            JOptionPane.showMessageDialog(window, msg, "TwinProxy Jar 诊断",
                    "FAIL".equals(verdict) ? JOptionPane.ERROR_MESSAGE : JOptionPane.INFORMATION_MESSAGE);
        } catch (Throwable t) {
            PatchLog.error("【诊断】生成报告异常：" + t);
            JOptionPane.showMessageDialog(window, "生成失败：" + t, "TwinProxy Jar 诊断",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    private static void refreshDiag() {
        if (diagLabel != null) {
            diagLabel.setText(diagnosticText());
        }
    }

    private static void startDiagTimer() {
        if (diagTimer != null) {
            return;
        }
        diagTimer = new javax.swing.Timer(1000, e -> refreshDiag());
        diagTimer.setInitialDelay(300);
        diagTimer.start();
    }

    // ================= 功能开关 =================

    private static JPanel buildToggles() {
        JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));

        PatchConfig c = PatchConfig.CURRENT != null ? PatchConfig.CURRENT : new PatchConfig();

        // 日志
        JPanel logGroup = group("日志");
        JCheckBox logEnabled = chk("写入日志文件 (log.enabled)", c.log.enabled);
        JCheckBox logDetails = chk("记录详细调试 (tolerance.logDetails)", c.tolerance.logDetails);
        logGroup.add(logEnabled);
        logGroup.add(logDetails);

        // 协议
        JPanel protoGroup = group("协议信息");
        JCheckBox protoInfo = chk("打印协议信息 (protocol.logInfo)", c.protocol.logInfo);
        JCheckBox protoToast = chk("协议 Toast 提示 (protocol.showToast)", c.protocol.showToast);
        protoGroup.add(protoInfo);
        protoGroup.add(protoToast);

        // 重连
        JPanel rcGroup = group("断线自动重连");
        JCheckBox rcEnabled = chk("启用自动重连 (reconnect.enabled)", c.reconnect.enabled);
        rcGroup.add(rcEnabled);
        JSpinner rcAttempts = spinner(rcGroup, "重连次数 (reconnect.attempts)", c.reconnect.attempts, 0, 20);
        JSpinner rcDelay = spinner(rcGroup, "重连间隔秒 (reconnect.delaySeconds)", c.reconnect.delaySeconds, 1, 120);

        // 中文
        JPanel cnGroup = group("中文提示");
        JCheckBox cnKick = chk("翻译踢出原因 (chinese.translateKick)", c.chinese.translateKick);
        JCheckBox cnToast = chk("翻译 Toast (chinese.translateToast)", c.chinese.translateToast);
        cnGroup.add(cnKick);
        cnGroup.add(cnToast);

        // 容错
        JPanel tolGroup = group("解码容错");
        JCheckBox tolRegistry = chk("跳过注册表解码失败 (tolerance.skipRegistry)", c.tolerance.skipRegistry);
        JCheckBox tolTags = chk("跳过标签解码失败 (tolerance.skipTags)", c.tolerance.skipTags);
        tolGroup.add(tolRegistry);
        tolGroup.add(tolTags);
        JSpinner tolToast = spinner(tolGroup, "容错提示频率 (tolerance.toastEvery)", c.tolerance.toastEvery, 1, 100);

        // v1.1.3.4: DROP 包管理开关已从面板移除,只由 TwinProxy.json 的 policy.rules 驱动。
        // 面板开关会改写 DLL 与 Agent 共用的同一份规则集，容易和配置文件互相覆盖，统一收到配置侧。
        JLabel dropHint = new JLabel("DROP 包由 TwinProxy.json 的 policy.rules 控制，面板不再提供开关");
        dropHint.setFont(zhFont(Font.PLAIN, 11));
        dropHint.setForeground(new Color(0x6B7280));

        panel.add(logGroup);
        panel.add(protoGroup);
        panel.add(rcGroup);
        panel.add(cnGroup);
        panel.add(tolGroup);
        panel.add(dropHint);

        // 操作按钮
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        JButton save = new JButton("保存配置（立即生效）");
        JButton reset = new JButton("恢复默认");
        JButton openCfg = new JButton("打开配置文件");
        actions.add(save);
        actions.add(reset);
        actions.add(openCfg);
        panel.add(actions);

        save.addActionListener(e -> {
            PatchConfig c2 = PatchConfig.CURRENT != null ? PatchConfig.CURRENT : new PatchConfig();
            c2.log.enabled = logEnabled.isSelected();
            c2.tolerance.logDetails = logDetails.isSelected();
            c2.protocol.logInfo = protoInfo.isSelected();
            c2.protocol.showToast = protoToast.isSelected();
            c2.reconnect.enabled = rcEnabled.isSelected();
            c2.reconnect.attempts = (Integer) rcAttempts.getValue();
            c2.reconnect.delaySeconds = (Integer) rcDelay.getValue();
            c2.chinese.translateKick = cnKick.isSelected();
            c2.chinese.translateToast = cnToast.isSelected();
            c2.tolerance.skipRegistry = tolRegistry.isSelected();
            c2.tolerance.skipTags = tolTags.isSelected();
            c2.tolerance.toastEvery = (Integer) tolToast.getValue();
            // v1.1.3.4: DROP 规则不再由面板改写，policy.rules 原样保留，
            // 要增删规则请直接编辑 TwinProxy.json（DLL 与 Agent 读同一份）。
            PatchConfig.CURRENT = c2;
            PatchConfig.save();
            PatchLog.info("【GUI】配置已保存（reconnect=" + c2.reconnect.enabled + "）");
            JOptionPane.showMessageDialog(window, "配置已保存，热重载即时生效。", "TwinProxy",
                    JOptionPane.INFORMATION_MESSAGE);
        });
        reset.addActionListener(e -> {
            PatchConfig.CURRENT = new PatchConfig();
            PatchConfig.save();
            PatchLog.info("【GUI】配置已恢复默认");
            JOptionPane.showMessageDialog(window, "已恢复默认配置并保存。", "TwinProxy",
                    JOptionPane.INFORMATION_MESSAGE);
            // 重建窗口刷新全部勾选状态
            if (window != null) window.dispose();
            open();
        });
        openCfg.addActionListener(e -> openExplorer(PatchConfig.configFile().toString()));

        return panel;
    }

    private static JPanel group(String title) {
        JPanel p = new JPanel(new GridLayout(0, 1, 4, 4));
        p.setBorder(BorderFactory.createTitledBorder(BorderFactory.createLineBorder(new Color(0x88AACC)), title));
        return p;
    }

    private static JCheckBox chk(String label, boolean value) {
        return new JCheckBox(label, value);
    }

    /* v1.1.3.5: 标签行必须真正挂进父容器。原先只 return 了 JSpinner， */
    private static JSpinner spinner(JPanel parent, String label, int value, int min, int max) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        row.add(new JLabel(label));
        JSpinner s = new JSpinner(new SpinnerNumberModel(value, min, max, 1));
        s.setPreferredSize(new Dimension(70, 26));
        row.add(s);
        parent.add(row);
        return s;
    }

    private static void openExplorer(String dir) {
        try {
            File f = new File(dir);
            if (f.exists() && Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(f);
            }
        } catch (Throwable t) {
            PatchLog.warn("【GUI】打开目录失败: " + t);
        }
    }

    // ================= 辅助 =================


    private static String diagnosticText() {
        StringBuilder sb = new StringBuilder();
        sb.append("TwinProxyPatch v").append(TwinProxyPatch.runtimeVersion());
        // 注入时长（Agent 版有值；Fabric 版 0）
        try {
            Class<?> a = Class.forName("com.twinproxypatch.agent.TwinPatchAgent");
            java.lang.reflect.Method m = a.getMethod("uptimeMillis");
            long sec = ((Number) m.invoke(null)).longValue() / 1000L;
            sb.append("  |  已运行 ").append(sec / 60).append("分").append(sec % 60).append("秒");
        } catch (Throwable t) {
            // 非 Agent 版（Fabric Mod 版无 TwinPatchAgent）预期失败,不显示运行时长
            PatchLog.warn("读取注入时长失败（非 Agent 版属预期）: " + t);
        }
        // 实时连接状态（v1.0.8.4；v1.2.1.7 修主菜单误报「单人游戏」）
        if (PatchCore.isConnected()) {
            sb.append("  |  状态: 已连接").append(PatchCore.lastTarget().isEmpty() ? "" : " → " + PatchCore.lastTarget());
        } else if (!PatchCore.isInWorld()) {
            sb.append("  |  状态: 未连接");
        } else if (PatchCore.isSinglePlayer()) {
            sb.append("  |  状态: 单人游戏");
        } else {
            sb.append("  |  状态: 已进入世界");
        }
        if (PatchCore.connectCount() > 0) {
            sb.append("  |  累计连接 ").append(PatchCore.connectCount()).append(" 次");
        }
        if (PatchCore.packetsIn() > 0 || PatchCore.packetsDropped() > 0) {
            sb.append("  |  收包 ").append(PatchCore.packetsIn())
                    .append(" / 吞包 ").append(PatchCore.packetsDropped());
        }
        sb.append("  |  配置: ").append(PatchConfig.configFile());
        sb.append("  |  日志: ").append(PatchLog.logFilePath());
        return sb.toString();
    }

    private static void startRefresh() {
        // 打开窗口后启动诊断条定时刷新（日志 Tab 已移除）
        startDiagTimer();
    }

    private static void stopRefresh() {
        if (diagTimer != null) {
            diagTimer.stop();
            diagTimer = null;
        }
    }
}

