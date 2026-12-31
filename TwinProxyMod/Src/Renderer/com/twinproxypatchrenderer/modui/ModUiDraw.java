package com.twinproxypatchrenderer.modui;

import net.minecraft.class_10799;
import net.minecraft.class_2960;
import net.minecraft.class_310;
import net.minecraft.class_327;
import net.minecraft.class_332;

import java.util.ArrayList;
import java.util.List;

/**
 * 把解算好的 ModUI 树画到 HUD 上。
 *
 * intermediary：
 *   class_332  = DrawContext
 *   class_327  = TextRenderer     method_1727(String) = 字符串宽度
 *   class_310  = MinecraftClient
 *   class_10799.field_56883 = RenderPipelines.GUI_TEXTURED
 *   class_2960 = Identifier
 *
 * 纹理统一走 method_25293（带 color 的完整 drawTexture）：
 *   (RenderPipeline, Identifier, x, y, u, v, w, h, regionW, regionH, texW, texH, color)
 * texW/texH 传贴图总尺寸，u/v/regionW/regionH 传要取的子区域，两者共同决定 UV。
 */
public final class ModUiDraw {

    private ModUiDraw() {}

    public static void draw(class_332 ctx, ModUiTree tree) {
        if (ctx == null || tree == null) return;
        class_310 mc = class_310.method_1551();
        if (mc == null) return;
        class_327 font = mc.field_1772;

        // 每帧限量把下载好的纹理推上 GPU
        ModUiTexture.tick();

        List<ModUiNode> flat = new ArrayList<>();
        for (ModUiNode c : tree.root.children) ModUiTree.collect(c, flat);

        for (ModUiNode n : flat) {
            if (!n.visible) continue;
            if (n.rw <= 0 || n.rh <= 0) continue;
            drawOne(ctx, font, n);
        }
    }

    private static void drawOne(class_332 ctx, class_327 font, ModUiNode n) {
        int x1 = Math.round(n.rx);
        int y1 = Math.round(n.ry);
        int x2 = Math.round(n.rx + n.rw);
        int y2 = Math.round(n.ry + n.rh);
        int w = x2 - x1;
        int h = y2 - y1;
        if (w <= 0 || h <= 0) return;

        // SetRotateAngle / Rotate：绕元素内的轴心转
        org.joml.Matrix3x2fStack ms = null;
        if (n.rotAngle != 0f) {
            try {
                ms = ctx.method_51448();
                float px = n.rx + n.rw * n.rotPivotX;
                float py = n.ry + n.rh * n.rotPivotY;
                ms.pushMatrix();
                ms.translate(px, py);
                ms.rotate((float) Math.toRadians(n.rotAngle));
                ms.translate(-px, -py);
            } catch (Throwable t) {
                ms = null;
            }
        }
        try {
            drawOne0(ctx, font, n, x1, y1, x2, y2, w, h);
        } finally {
            if (ms != null) {
                try {
                    ms.popMatrix();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void drawOne0(class_332 ctx, class_327 font, ModUiNode n,
                                 int x1, int y1, int x2, int y2, int w, int h) {
        // 1. 底色：有纹理时也铺，当半透明衬底用（和官方一致）
        if (n.hasColor) {
            int c = n.colorARGB();
            if ((c >>> 24) > 0) ctx.method_25294(x1, y1, x2, y2, c);
        }

        // 2. 纹理
        if (n.hasTexture()) drawTexture(ctx, n, x1, y1, w, h);

        // 3. 文字
        if (font != null && n.text != null && !n.text.isEmpty()) {
            int tc = n.hasColor ? n.colorARGB() : withAlpha(0xFFFFFFFF, n.alpha);
            int tx = x1;
            if ("center".equalsIgnoreCase(n.textAlignment)) {
                tx = x1 + (w - font.method_1727(n.text)) / 2;
            } else if ("right".equalsIgnoreCase(n.textAlignment)) {
                tx = x2 - font.method_1727(n.text);
            }
            if (n.textShadow) ctx.method_25303(font, n.text, tx, y1, tc);
            else ctx.method_51433(font, n.text, tx, y1, tc, false);
        }
    }

    /** 把一个 alpha 值合到 ARGB 上 */
    private static int withAlpha(int argb, float alpha) {
        int a = Math.round(((argb >>> 24) & 0xFF) * Math.max(0f, Math.min(1f, alpha)));
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    /** 纹理的 tint：alpha × SetSpriteColor 的 rgb */
    private static int tintOf(ModUiNode n) {
        int a = Math.round(255 * Math.max(0f, Math.min(1f, n.alpha)));
        if (a <= 0) a = 0;
        int r = 255, g = 255, b = 255;
        if (n.hasSpriteColor) {
            r = Math.round(255 * Math.max(0f, Math.min(1f, n.sprR)));
            g = Math.round(255 * Math.max(0f, Math.min(1f, n.sprG)));
            b = Math.round(255 * Math.max(0f, Math.min(1f, n.sprB)));
        }
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static void drawTexture(class_332 ctx, ModUiNode n, int x, int y, int w, int h) {
        int argb = tintOf(n);

        class_2960 id = null;
        // SetTextureUrl 优先，其次 SetSprite，最后 uiJson 里带的 textureRef
        if (n.textureUrl != null && !n.textureUrl.isEmpty()) {
            String key = n.textureCacheKey != null ? n.textureCacheKey : n.textureRef;
            id = ModUiTexture.get(n.textureUrl, key);
        }
        if (id == null && n.spritePath != null && !n.spritePath.isEmpty()) {
            id = ModUiTexture.get(n.spritePath, n.spritePath);
            if (id == null) id = resolveLocal(n.spritePath);
        }
        if (id == null) id = resolveLocal(n.textureRef);
        if (id == null) return;

        int[] dim = ModUiTexture.dims(id);
        int texW = dim != null ? dim[0] : w;
        int texH = dim != null ? dim[1] : h;
        if (texW <= 0 || texH <= 0) return;

        // 九宫格
        if (n.nineSlice) {
            drawNineSlice(ctx, n, id, x, y, w, h, texW, texH, argb);
            return;
        }

        // 等比 contain（不裁不拉伸，居中留边）
        if ("imageElongate".equalsIgnoreCase(n.type) || "imageTop".equalsIgnoreCase(n.type)) {
            float scale = Math.min((float) w / texW, (float) h / texH);
            int dw = Math.max(1, Math.round(texW * scale));
            int dh = Math.max(1, Math.round(texH * scale));
            int dx = x + (w - dw) / 2;
            int dy = y + (h - dh) / 2;
            ctx.method_25293(class_10799.field_56883, id, dx, dy, 0f, 0f, dw, dh, dw, dh, texW, texH, argb);
            return;
        }

        // 精灵图动画
        if (n.hasSequence && n.seqFrameW > 0 && n.seqFrameH > 0 && n.seqSheetW > 0 && n.seqSheetH > 0) {
            int perRow = Math.max(1, Math.round(n.seqSheetW / n.seqFrameW));
            int perCol = Math.max(1, Math.round(n.seqSheetH / n.seqFrameH));
            int total = Math.max(1, perRow * perCol);
            float elapsed = (System.currentTimeMillis() - n.seqStartTime) / 1000f;
            int frame = (int) (elapsed / n.seqInterval);
            if (frame < 0) frame = 0;
            frame = n.seqLoop ? (frame % total) : Math.min(frame, total - 1);
            int col = frame % perRow;
            int row = frame / perRow;
            float fu = col * n.seqFrameW;
            float fv = row * n.seqFrameH;
            int sheetW = Math.max(Math.round(n.seqSheetW), texW);
            int sheetH = Math.max(Math.round(n.seqSheetH), texH);
            ctx.method_25293(class_10799.field_56883, id, x, y, fu, fv, w, h,
                    Math.round(n.seqFrameW), Math.round(n.seqFrameH), sheetW, sheetH, argb);
            return;
        }

        // UV 子区域
        if (n.uvW > 0 && n.uvH > 0) {
            ctx.method_25293(class_10799.field_56883, id, x, y, n.uvX, n.uvY, w, h,
                    Math.round(n.uvW), Math.round(n.uvH), texW, texH, argb);
            return;
        }

        // 整张拉伸
        ctx.method_25293(class_10799.field_56883, id, x, y, 0f, 0f, w, h, w, h, texW, texH, argb);
    }

    /** 九宫格：四角原样、边和中心拉伸。 */
    private static void drawNineSlice(class_332 ctx, ModUiNode n, class_2960 id,
                                      int x, int y, int w, int h, int texW, int texH, int argb) {
        int sl = n.nsLeft, st = n.nsTop, sr = n.nsRight, sb = n.nsBottom;
        if (sl + sr > w) { sl = w / 2; sr = w - sl; }
        if (st + sb > h) { st = h / 2; sb = h - st; }

        int cw = w - sl - sr;
        int ch = h - st - sb;
        int tcw = texW - n.nsLeft - n.nsRight;
        int tch = texH - n.nsTop - n.nsBottom;

        if (st > 0 && sl > 0) slice(ctx, id, x, y, sl, st, 0, 0, n.nsLeft, n.nsTop, texW, texH, argb);
        if (st > 0 && cw > 0 && tcw > 0) slice(ctx, id, x + sl, y, cw, st, n.nsLeft, 0, tcw, n.nsTop, texW, texH, argb);
        if (st > 0 && sr > 0) slice(ctx, id, x + sl + cw, y, sr, st, texW - sr, 0, sr, n.nsTop, texW, texH, argb);

        if (ch > 0 && sl > 0) slice(ctx, id, x, y + st, sl, ch, 0, n.nsTop, n.nsLeft, tch, texW, texH, argb);
        if (ch > 0 && cw > 0 && tcw > 0 && tch > 0) slice(ctx, id, x + sl, y + st, cw, ch, n.nsLeft, n.nsTop, tcw, tch, texW, texH, argb);
        if (ch > 0 && sr > 0) slice(ctx, id, x + sl + cw, y + st, sr, ch, texW - sr, n.nsTop, sr, tch, texW, texH, argb);

        if (sb > 0 && sl > 0) slice(ctx, id, x, y + st + ch, sl, sb, 0, texH - sb, n.nsLeft, sb, texW, texH, argb);
        if (sb > 0 && cw > 0 && tcw > 0) slice(ctx, id, x + sl, y + st + ch, cw, sb, n.nsLeft, texH - sb, tcw, sb, texW, texH, argb);
        if (sb > 0 && sr > 0) slice(ctx, id, x + sl + cw, y + st + ch, sr, sb, texW - sr, texH - sb, sr, sb, texW, texH, argb);
    }

    private static void slice(class_332 ctx, class_2960 id, int x, int y, int w, int h,
                              int u, int v, int rw, int rh, int texW, int texH, int argb) {
        if (w <= 0 || h <= 0 || rw <= 0 || rh <= 0) return;
        ctx.method_25293(class_10799.field_56883, id, x, y, u, v, w, h, rw, rh, texW, texH, argb);
    }

    /** 不带 http 的资源名，转成 Identifier。 */
    private static class_2960 resolveLocal(String ref) {
        if (ref == null || ref.isEmpty()) return null;
        try {
            String s = ref.trim();
            if (s.startsWith("textures/")) s = s.substring("textures/".length());
            if (s.endsWith(".png")) s = s.substring(0, s.length() - 4);
            if (s.contains(":")) return class_2960.method_60654(s);
            String ns = "minecraft";
            if (s.startsWith("modui/") || s.startsWith("twinproxy")) ns = "twinproxypatchrenderer";
            return class_2960.method_60654(ns + ":" + s);
        } catch (Throwable t) {
            return null;
        }
    }
}
