package com.twinproxypatchrenderer.modui.ec;

import net.minecraft.class_327;

/**
 * TextRenderer 在 1.21.11 intermediary 下没有双参 trimToWidth，
 * 这里用二分补一个等价实现：按像素宽把字符串截断到 maxWidth 以内。
 */
public final class EcText {

    private EcText() {}

    public static String trim(String s, int maxWidth, class_327 font) {
        if (s == null || s.isEmpty()) return "";
        if (font == null) return s;
        if (maxWidth <= 0) return "";
        if (font.method_1727(s) <= maxWidth) return s;
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (font.method_1727(s.substring(0, mid)) <= maxWidth) lo = mid;
            else hi = mid - 1;
        }
        return s.substring(0, Math.max(0, lo));
    }
}
