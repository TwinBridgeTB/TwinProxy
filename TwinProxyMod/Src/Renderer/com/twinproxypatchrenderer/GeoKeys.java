package com.twinproxypatchrenderer;

import com.twinproxypatchrenderer.geo.GeoAnim;
import net.minecraft.class_310;
import org.lwjgl.glfw.GLFW;

// 全局调试键：贴图模式 / 新旧对照 / 动画时间轴
public final class GeoKeys {

    // 0 正常 1 uv 渐变 2 棋盘
    public static volatile int texMode;
    public static volatile boolean contrast;
    private static volatile String hint = "";

    private static final boolean[] DOWN = new boolean[512];
    private static final String[] TEX_NAME = {"normal", "uv-grad", "checker"};

    private GeoKeys() {}

    public static String hint() {
        return hint;
    }

    public static String texName() {
        return TEX_NAME[texMode];
    }

    public static void poll() {
        try {
            class_310 mc = class_310.method_1551();
            if (mc == null || mc.field_1724 == null) return;
            long win = mc.method_22683().method_4490();
            if (win == 0L) return;
            boolean noGui = mc.field_1755 == null;

            if (edge(win, GLFW.GLFW_KEY_F4)) {
                texMode = (texMode + 1) % TEX_NAME.length;
                hint = "贴图 " + TEX_NAME[texMode];
                RLog.info("调试贴图模式 " + TEX_NAME[texMode]);
            }
            if (edge(win, GLFW.GLFW_KEY_F9)) {
                contrast = !contrast;
                hint = contrast ? "新旧 UV 同屏对照 开" : "同屏对照 关";
                RLog.info(hint);
            }
            // 单字母键只在没有界面时收，免得聊天框里误触
            if (noGui && edge(win, GLFW.GLFW_KEY_P)) {
                GeoAnim.togglePause();
                hint = GeoAnim.paused() ? "动画暂停" : "动画继续";
            }
            if (noGui && edge(win, GLFW.GLFW_KEY_O)) {
                GeoAnim.nextSpeed();
                hint = "动画 " + GeoAnim.speed() + "x";
            }
            // F10：开 ModUI 交互界面（EC 下发的自定义 UI，带鼠标可点）
            if (noGui && edge(win, GLFW.GLFW_KEY_F10)) {
                if (com.twinproxypatchrenderer.modui.ModUiHud.get().hasAny()) {
                    mc.method_1507(new com.twinproxypatchrenderer.modui.ModUiScreen());
                    hint = "ModUI 界面";
                } else {
                    hint = "ModUI 没数据";
                    RLog.info("ModUI 界面没数据 " + com.twinproxypatchrenderer.modui.ModUiHud.get().stat());
                }
            }
        } catch (Throwable t) {
            RLog.info("调试键轮询失败 " + t);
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
