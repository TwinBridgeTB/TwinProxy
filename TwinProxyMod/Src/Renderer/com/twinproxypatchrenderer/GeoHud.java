package com.twinproxypatchrenderer;

import com.twinproxypatchrenderer.geo.GeoAnim;
import net.minecraft.class_327;
import net.minecraft.class_310;
import net.minecraft.class_332;

// 左上角面板：包速率 + 四档热力条 + 渲染计数；-Dtwin.wire=1 时再列骨骼
public final class GeoHud {

    private static final int BG = 0x9A000000;
    private static final int EDGE = 0xFF3B82F6;
    private static final int FG = 0xFFE8E8E8;
    private static final int DIM = 0xFF9AA0A6;
    private static final int TUNE = 0xFF22D3EE;
    private static final int SNAP = 0xFFF472B6;
    private static final int DBG = 0xFFA78BFA;
    // 小 → 巨，绿黄橙红
    private static final int[] HEAT = {0xFF2ECC71, 0xFFF1C40F, 0xFFE67E22, 0xFFE74C3C};

    private GeoHud() {}

    public static void draw(class_332 ctx) {
        if (!GeoTune.HUD) return;
        try {
            class_310 mc = class_310.method_1551();
            if (mc == null || mc.field_1724 == null) return;
            class_327 f = mc.field_1772;
            if (f == null) return;
            GeoStat.tick();

            boolean tune = GeoAdjust.active();
            int x = 4;
            int y = 4;
            int w = 178;
            int rows = GeoTune.WIRE ? Math.min(10, GeoStat.BONES.length) : 0;
            boolean snap = GeoSnap.active()
                    || (GeoSnap.hint() != null && !GeoSnap.hint().isEmpty());
            int extra = (tune ? 3 : 1) + (snap ? 1 : 0);
            int h = 73 + rows * 9 + extra * 10;

            ctx.method_25294(x, y, x + w, y + h, BG);
            ctx.method_25294(x, y, x + w, y + 1, EDGE);
            ctx.method_25294(x, y + h - 1, x + w, y + h, 0x33FFFFFF);

            int ty = y + 4;
            ctx.method_25303(f, "TwinProxy Renderer  " + TwinProxyPatchRenderer.VER, x + 5, ty, FG);
            ty += 11;
            ctx.method_25303(f, "pkt/s " + GeoStat.RATE_PKT + "   " + kb(GeoStat.RATE_BYTES) + "/s", x + 5, ty, DIM);
            ty += 11;

            // 四档占比条，整条 4px
            long b1 = GeoStat.B1.get();
            long b2 = GeoStat.B2.get();
            long b3 = GeoStat.B3.get();
            long b4 = GeoStat.B4.get();
            long tot = b1 + b2 + b3 + b4;
            int bx = x + 5;
            int right = x + w - 5;
            ctx.method_25294(bx, ty, right, ty + 4, 0x33000000);
            if (tot > 0) {
                long[] v = {b1, b2, b3, b4};
                for (int i = 0; i < 4; i++) {
                    int seg = (int) (v[i] * (right - bx) / tot);
                    if (seg <= 0) continue;
                    ctx.method_25294(bx, ty, bx + seg, ty + 4, HEAT[i]);
                    bx += seg;
                }
            }
            ty += 8;
            ctx.method_25303(f, "in " + tot + "  <64 " + b1 + "  <512 " + b2 + "  <4K " + b3 + "  4K+ " + b4,
                    x + 5, ty, DIM);
            ty += 11;
            ctx.method_25303(f, "geo " + GeoStat.DRAWN.get() + " cube " + GeoStat.CUBES.get()
                    + " tex " + GeoStat.RELOAD.get() + " json " + GeoStat.GEO_RELOAD.get(), x + 5, ty, DIM);
            ty += 11;
            ctx.method_25303(f, com.twinproxypatchrenderer.blockgeo.BlockGeoSwap.stat(), x + 5, ty, DIM);
            ty += 11;
            ctx.method_25303(f, GeoKeys.texName() + "  cmp " + (GeoKeys.contrast ? "1" : "0")
                    + "  anim " + (GeoAnim.paused() ? "hold" : n(GeoAnim.speed()) + "x")
                    + "  " + n(GeoAnim.phase()) + "s", x + 5, ty, DBG);
            ty += 11;

            if (tune) {
                GeoAdjust.Tune t = GeoAdjust.get(GeoAdjust.target());
                ctx.method_25303(f, "tune " + GeoAdjust.target() + "  " + GeoAdjust.hint(), x + 5, ty, TUNE);
                ty += 10;
                if (t != null) {
                    ctx.method_25303(f, "d " + n(t.dx) + " " + n(t.dy) + " " + n(t.dz)
                            + "  s " + n(t.scale), x + 5, ty, TUNE);
                    ty += 10;
                    ctx.method_25303(f, "r " + n(t.rx) + " " + n(t.ry) + " " + n(t.rz), x + 5, ty, TUNE);
                    ty += 10;
                }
            } else {
                ctx.method_25303(f, "F7 tune   F10 snap", x + 5, ty, DIM);
                ty += 10;
            }

            if (GeoSnap.active()) {
                ctx.method_25303(f, "snap " + GeoSnap.step() + "/8  " + GeoSnap.hint(), x + 5, ty, SNAP);
            } else if (GeoSnap.hint() != null && !GeoSnap.hint().isEmpty()) {
                ctx.method_25303(f, GeoSnap.hint(), x + 5, ty, SNAP);
            }

            ty = y + h - 10 - rows * 9;
            if (GeoTune.WIRE) {
                ctx.method_25303(f, "bone " + GeoStat.BONES.length, x + 5, ty, FG);
                ty += 10;
                String[] bn = GeoStat.BONES;
                int n = Math.min(10, bn.length);
                for (int i = 0; i < n; i++) {
                    ctx.method_25303(f, "  " + bn[i], x + 5, ty, DIM);
                    ty += 9;
                }
            }
        } catch (Throwable t) {
            RLog.info("hud err " + t);
        }
    }

    private static String n(float v) {
        return String.format("%.2f", v);
    }

    private static String kb(long b) {
        if (b < 1024L) return b + "B";
        if (b < 1024L * 1024L) return String.format("%.1fK", b / 1024.0);
        return String.format("%.1fM", b / 1048576.0);
    }
}
