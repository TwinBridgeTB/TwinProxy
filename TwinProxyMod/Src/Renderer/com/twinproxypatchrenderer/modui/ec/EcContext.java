package com.twinproxypatchrenderer.modui.ec;

import net.minecraft.class_10799;
import net.minecraft.class_2960;
import net.minecraft.class_327;
import net.minecraft.class_332;
import org.joml.Matrix3x2fStack;

/**
 * 官方 ModUIClient 的元素层是按 yarn 名写的（context.enableScissor / drawTexture / drawText ...）。
 * 我们 Renderer 编的是 intermediary，这里做一层薄包装，把 yarn 同名签名转成 intermediary，
 * 让官方 UIElement 系列原样跑，不改它们一行绘制逻辑。
 *
 * intermediary 对照（javap 实证）：
 *   class_332.method_44379(IIII)  = enableScissor
 *   class_332.method_44380()      = disableScissor
 *   class_332.method_25294        = fill
 *   class_332.method_51433        = drawText(..., boolean shadow)
 *   class_332.method_25303        = drawText(...)  带阴影
 *   class_332.method_51448        = getMatrices -> Matrix3x2fStack
 *   class_332.method_25293        = drawTexture(pipeline,id,x,y,u,v,w,h,rw,rh,tw,th,color)
 *   class_10799.field_56883       = RenderPipelines.GUI_TEXTURED
 */
public final class EcContext {

    /** RenderPipelines.GUI_TEXTURED */
    public static final Object GUI = class_10799.field_56883;

    public final class_332 ctx;

    public EcContext(class_332 ctx) {
        this.ctx = ctx;
    }

    public Matrix3x2fStack getMatrices() {
        return ctx.method_51448();
    }

    public void enableScissor(int x1, int y1, int x2, int y2) {
        ctx.method_44379(x1, y1, x2, y2);
    }

    public void disableScissor() {
        ctx.method_44380();
    }

    public void fill(int x1, int y1, int x2, int y2, int color) {
        ctx.method_25294(x1, y1, x2, y2, color);
    }

    public void drawText(class_327 font, String s, int x, int y, int color, boolean shadow) {
        ctx.method_51433(font, s, x, y, color, shadow);
    }

    public void drawText(class_327 font, String s, int x, int y, int color) {
        ctx.method_25303(font, s, x, y, color);
    }

    /** 官方 9 数值版：(x,y,u,v,w,h,texW,texH,color)，UV 区域等于屏幕尺寸 */
    public void drawTexture(Object pipeline, class_2960 id, int x, int y, float u, float v,
                            int w, int h, int texW, int texH, int color) {
        ctx.method_25293(class_10799.field_56883, id, x, y, u, v, w, h, w, h, texW, texH, color);
    }

    /** 官方 11 数值版：(x,y,u,v,w,h,rw,rh,texW,texH,color)，UV 区域可独立于屏幕尺寸 */
    public void drawTexture(Object pipeline, class_2960 id, int x, int y, float u, float v,
                            int w, int h, int rw, int rh, int texW, int texH, int color) {
        ctx.method_25293(class_10799.field_56883, id, x, y, u, v, w, h, rw, rh, texW, texH, color);
    }
}
