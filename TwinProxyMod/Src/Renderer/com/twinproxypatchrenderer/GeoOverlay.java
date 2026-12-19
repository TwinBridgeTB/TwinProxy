package com.twinproxypatchrenderer;

import net.minecraft.class_1011;
import net.minecraft.class_1043;
import net.minecraft.class_1060;
import net.minecraft.class_2960;
import net.minecraft.class_310;

// 调试贴图：uv 渐变（红=u 绿=v）与棋盘格，用来一眼看 uv 落点
public final class GeoOverlay {

    private static final class_2960 GRAD = class_2960.method_60654("twinproxypatch:dbg_grad");
    private static final class_2960 GRID = class_2960.method_60654("twinproxypatch:dbg_grid");

    private static boolean gradDone;
    private static boolean gridDone;

    private GeoOverlay() {}

    // 渲染侧调用：按模式换贴图，失败一律回原贴图
    public static class_2960 tex(class_2960 normal) {
        int m = GeoKeys.texMode;
        if (m == 0) return normal;
        try {
            boolean ok = m == 1 ? ensureGrad() : ensureGrid();
            return ok ? (m == 1 ? GRAD : GRID) : normal;
        } catch (Throwable t) {
            RLog.info("调试贴图失败 " + t);
            return normal;
        }
    }

    private static boolean ensureGrad() {
        if (gradDone) return true;
        class_1011 img = new class_1011(256, 256, false);
        try {
            for (int y = 0; y < 256; y++) {
                for (int x = 0; x < 256; x++) {
                    // ABGR：红通道跟 u，绿通道跟 v
                    img.method_4305(x, y, 0xFF000000 | (0x30 << 16) | (y << 8) | x);
                }
            }
            register(GRAD, img, "twin-uv-grad");
            gradDone = true;
            RLog.info("调试贴图 uv-grad 就绪");
            return true;
        } catch (Throwable t) {
            img.close();
            throw t;
        }
    }

    private static boolean ensureGrid() {
        if (gridDone) return true;
        class_1011 img = new class_1011(64, 64, false);
        try {
            int cell = 8;
            for (int y = 0; y < 64; y++) {
                for (int x = 0; x < 64; x++) {
                    boolean w = (((x / cell) + (y / cell)) & 1) == 0;
                    img.method_4305(x, y, w ? 0xFFE8E8E8 : 0xFF202020);
                }
            }
            register(GRID, img, "twin-checker");
            gridDone = true;
            RLog.info("调试贴图 checker 就绪");
            return true;
        } catch (Throwable t) {
            img.close();
            throw t;
        }
    }

    private static void register(class_2960 id, class_1011 img, String label) {
        class_1060 tm = class_310.method_1551().method_1531();
        class_1043 dyn = new class_1043((java.util.function.Supplier<String>) () -> label, img);
        tm.method_4616(id, dyn);
    }
}
