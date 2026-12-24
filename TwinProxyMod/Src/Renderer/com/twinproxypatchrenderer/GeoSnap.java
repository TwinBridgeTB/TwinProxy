package com.twinproxypatchrenderer;

import net.minecraft.class_1011;
import net.minecraft.class_310;
import net.minecraft.class_318;
import net.minecraft.class_4587;
import org.joml.Quaternionf;
import org.lwjgl.glfw.GLFW;

import java.io.File;

// 八角度快照：模型绕 y 轴每 45° 拍一张，直接抠 framebuffer 落盘成 png
// 游戏只管出料，九宫格由脚本拼
public final class GeoSnap {

    // v1.2.8.8: 加 -Dtwin.snapdir 覆盖，换机器不用改源码
    public static final File DIR = new File(System.getProperty("twin.snapdir",
            "D:\\Administrator\\mc\\1.21.8injector\\TwinProxy\\Temp\\FenXiTemp\\snap"));

    private static final Object LOCK = new Object();
    private static final boolean[] DOWN = new boolean[512];

    private static volatile int target = -1;
    private static volatile int step = -1;
    private static volatile boolean busy;
    private static volatile long busySince;
    private static volatile String hint = "";
    private static int wait;

    private GeoSnap() {}

    public static boolean active() {
        return step >= 0;
    }

    public static int step() {
        return step;
    }

    public static String hint() {
        return hint;
    }

    // 渲染侧：给当前模型叠一个绕 y 的偏角
    public static void apply(class_4587 m, int id) {
        int s = step;
        if (s < 0 || id != target) return;
        float y = s * 45f;
        if (y == 0f) return;
        m.method_22907(new Quaternionf().rotateY((float) Math.toRadians(y)));
    }

    // HUD 阶段每帧跑：按键触发 + 推进拍摄
    public static void tick() {
        if (!GeoTune.SNAP) return;
        try {
            class_310 mc = class_310.method_1551();
            if (mc == null) return;
            long win = mc.method_22683().method_4490();
            // v1.2.8.7: 界面打开时不收 F10，免得聊天或背包里误触发八角度连拍
            if (win != 0L && mc.field_1755 == null && edge(win, GLFW.GLFW_KEY_F10)) start();
            // v1.2.8.8: 截图回调如果没回来（帧缓冲异常之类），busy 会一直为真，
            // 步进永久卡住。超过 5 秒没推进就自己复位，不用人再按取消。
            if (busy && System.currentTimeMillis() - busySince > 5000L) {
                busy = false;
                step = -1;
                hint = "截图超时，已复位";
                RLog.info("八角度快照超时复位");
            }
            if (step < 0 || busy) return;

            // 让新角度先画一帧，避免拍到上一张
            if (++wait < 2) return;
            wait = 0;
            shoot(mc, step);
        } catch (Throwable t) {
            RLog.info("快照推进失败 " + t);
        }
    }

    private static void start() {
        if (step >= 0) {
            step = -1;
            hint = "已取消";
            return;
        }
        int id = GeoStat.LAST_ID;
        if (id <= 0) {
            hint = "还没有 geo 实体";
            return;
        }
        DIR.mkdirs();
        target = id;
        step = 0;
        wait = 0;
        busy = false;
        hint = "拍摄中 " + id;
        RLog.info("八角度快照开始 " + id + " -> " + DIR.getAbsolutePath());
    }

    private static void shoot(class_310 mc, int s) {
        synchronized (LOCK) {
            busy = true;
            busySince = System.currentTimeMillis();
        }
        int id = target;
        try {
            class_318.method_1663(mc.method_1522(), img -> {
                try {
                    DIR.mkdirs();
                    File f = new File(DIR, "snap-" + id + "-" + s + ".png");
                    img.method_4325(f);
                    RLog.info("快照 " + f.getName() + " " + img.method_4307() + "x" + img.method_4323());
                } catch (Throwable e) {
                    RLog.info("快照写盘失败 " + e);
                } finally {
                    try { img.close(); } catch (Throwable ignored) { }
                }
                synchronized (LOCK) {
                    int n = s + 1;
                    if (n >= 8) {
                        step = -1;
                        hint = "完成 " + id + " 共 8 张";
                        RLog.info("八角度快照完成 " + id);
                    } else {
                        step = n;
                        hint = "拍摄中 " + id + " " + n + "/8";
                        wait = 0;
                    }
                    busy = false;
                }
            });
        } catch (Throwable t) {
            RLog.info("快照调用失败 " + t);
            synchronized (LOCK) {
                step = -1;
                busy = false;
                hint = "失败，见日志";
            }
        }
    }

    private static boolean held(long win, int key) {
        return GLFW.glfwGetKey(win, key) == GLFW.GLFW_PRESS;
    }

    private static boolean edge(long win, int key) {
        if (key < 0 || key >= DOWN.length) return false;
        boolean now = held(win, key);
        boolean was = DOWN[key];
        DOWN[key] = now;
        return now && !was;
    }
}
