package com.twinproxypatchrenderer.modui.ec;

import net.minecraft.class_310;
import net.minecraft.class_327;

/**
 * 字体取用的统一入口。
 * 实机下就是 MinecraftClient.textRenderer；在没有客户端的离线环境（跑假包自测）里，
 * class_310.method_1551() 返回 null，这里返回 null 由 width() 走估算兜底，
 * 免得一个 NPE 把整棵树的布局解算打断。
 */
public final class EcFont {

    private EcFont() {}

    public static class_327 of() {
        try {
            class_310 mc = class_310.method_1551();
            return mc == null ? null : mc.field_1772;
        } catch (Throwable t) {
            return null;
        }
    }

    public static int width(String s, class_327 f) {
        if (s == null || s.isEmpty()) return 0;
        if (f != null) {
            try {
                return f.method_1727(s);
            } catch (Throwable ignored) {
            }
        }
        // 兜底：Bedrock 字体基准高 10px，等宽估 6px
        return s.length() * 6;
    }
}
