package com.twinproxypatchrenderer.geo;

import com.twinproxypatchrenderer.GeoAdjust;
import com.twinproxypatchrenderer.GeoSnap;
import com.twinproxypatchrenderer.GeoStat;
import com.twinproxypatchrenderer.GeoTextureHot;
import com.twinproxypatchrenderer.RLog;
import net.minecraft.class_10042;
import net.minecraft.class_11659;
import net.minecraft.class_12075;
import net.minecraft.class_1309;
import net.minecraft.class_1921;
import net.minecraft.class_2350;
import net.minecraft.class_2960;
import net.minecraft.class_4587;
import net.minecraft.class_5617;
import net.minecraft.class_630;
import net.minecraft.class_922;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;
import java.util.Map;

// 通用几何渲染器：只提供贴图和状态，绘制交给活体渲染器基类
public class GeoRenderer extends class_922<class_1309, class_10042, GeoModel> {

    private final class_2960 texture;
    // 旧整块 uv 的另一份模型，只给同屏对照用
    private final GeoModel legacyModel;
    private class_630 legacyRoot;

    public GeoRenderer(class_5617.class_5618 ctx, GeoModel model, class_2960 texture, float shadow) {
        this(ctx, model, texture, shadow, null);
    }

    public GeoRenderer(class_5617.class_5618 ctx, GeoModel model, class_2960 texture, float shadow, GeoModel legacy) {
        super(ctx, model, shadow);
        this.texture = texture;
        this.legacyModel = legacy;
        try {
            if (legacy != null) this.legacyRoot = (class_630) fld(legacy, "field_54014");
        } catch (Throwable ignored) {
        }
        // 原版 feature layer 会把自己的 state 子类型强转，geo state 过不去 → 只留模型本体
        try {
            field_4738.clear();
        } catch (Throwable t) {
            RLog.info("layer 清空失败 " + t);
        }
    }

    // 让 method_24302 走模型贴图层分支，否则三个开关全 false 会返回 null 不绘制
    @Override
    public boolean method_4056(class_10042 state) {
        return true;
    }

    // geo json 热重载：父类 field_4737 不是 final，直接换
    public void swapModel(GeoModel m) {
        if (m != null) this.field_4737 = m;
    }

    public GeoModel current() {
        return this.field_4737;
    }

    @Override
    public class_2960 method_3885(class_10042 state) {
        return com.twinproxypatchrenderer.GeoOverlay.tex(texture);
    }

    @Override
    public class_10042 method_55269() {
        return new GeoState();
    }

    // 渲染入口按 state.field_58171 回查渲染器，必须自己填类型
    @Override
    public void method_62354(class_1309 e, class_10042 s, float tick) {
        super.method_62354(e, s, tick);
        try {
            if (s instanceof GeoState) ((GeoState) s).renderer = this;
            s.field_58171 = e.method_5864();
            s.field_53453 = 1f;
        } catch (Throwable ignored) {
        }
    }

    private static boolean DBG;
    private static GeoModel bonesModel;

    @SuppressWarnings("unchecked")
    @Override
    public void method_4054(class_10042 state, class_4587 matrices, class_11659 queue, class_12075 cam) {
        if (!DBG) {
            DBG = true;
            try {
                boolean sw = method_4056(state);
                Object lay = method_24302(state, sw, false, false);
                class_630 root = (class_630) fld(field_4737, "field_54014");
                RLog.info("diag scale=" + state.field_53453
                        + " sw=" + sw
                        + " layer=" + (lay == null ? "null" : lay.getClass().getSimpleName())
                        + " tex=" + texture
                        + " vis=" + root.field_3665
                        + " pivot=" + root.field_3657 + "," + root.field_3656 + "," + root.field_3655);
                dumpTree(root, "root", 0, new int[]{12});
            } catch (Throwable t) {
                RLog.info("diag err " + t);
            }
        }
        try {
            GeoTextureHot.poll();
        } catch (Throwable ignored) {
        }
        try {
            com.twinproxypatchrenderer.GeoModelHot.poll();
        } catch (Throwable ignored) {
        }
        try {
            GeoAnim.apply(this.field_4737);
        } catch (Throwable t) {
            RLog.info("动画应用失败: id=" + (field_4737 != null ? field_4737.animId : -1) + " " + t);
        }
        try {
            selfDraw(state, matrices, queue);
        } catch (Throwable t) {
            RLog.info("自绘失败 " + t);
        }
    }

    // 不走父类提交队列，自己算变换后直接画裸模型树
    private void selfDraw(class_10042 state, class_4587 matrices, class_11659 queue) throws Exception {
        // v1.2.8.7: 模型没建好时 field_4737 为 null，原来直接 fld() 会每帧 NPE，
        // 被外层 catch 接住后每帧打一条日志，日志疯涨还拖慢渲染线程。先挡掉。
        class_630 root = TEST ? testRoot() : null;
        if (root == null) {
            if (field_4737 == null) return;
            root = (class_630) fld(field_4737, "field_54014");
        }
        class_1921 layer = method_24302(state, true, false, false);
        if (layer == null || root == null) return;
        float s = state.field_53453;
        if (s <= 0.01f) s = 1f;
        matrices.method_22903();
        matrices.method_22905(s, s, s);
        method_4058(state, matrices, state.field_53446, s);
        matrices.method_22905(-1f, -1f, 1f);
        matrices.method_46416(0f, -1.501f, 0f);
        // 调参与快照都挂在模型自身空间，不动机器人本体
        int id = field_4737 != null ? field_4737.animId : -1;
        GeoAdjust.apply(matrices, id);
        GeoSnap.apply(matrices, id);
        // 没有动画配置的模型：整体轻微摆动，看着不像雕塑
        if (com.twinproxypatchrenderer.GeoTune.BREATHE && id > 0 && !GeoAnim.hasClip(id)) {
            float t = GeoAnim.phase();
            matrices.method_22907(new org.joml.Quaternionf()
                    .rotateY((float) Math.toRadians(Math.sin(t * 1.6f) * 1.2f)));
            matrices.method_46416(0f, (float) Math.sin(t * 1.1f) * 0.012f, 0f);
        }
        int light = method_23622(state, method_23185(state));
        queue.method_73491(root, matrices, layer, light, 0, null);

        // 同屏对照：旁边再画一份旧整块 uv 模型，差一格并排
        if (com.twinproxypatchrenderer.GeoKeys.contrast && legacyRoot != null && legacyModel != null) {
            try {
                GeoAnim.apply(legacyModel);
            } catch (Throwable ignored) {
            }
            matrices.method_22903();
            matrices.method_46416(1.0f, 0f, 0f);
            queue.method_73491(legacyRoot, matrices, layer, light, 0, null);
            matrices.method_22909();
        }
        matrices.method_22909();

        GeoStat.LAST_ID = id;

        GeoStat.DRAWN.incrementAndGet();
        // v1.2.8.7: 原来每帧 new ArrayList + toArray，62 个实体就是每秒几万次分配。
        // 骨骼表只在换模型时变，用引用比对，换过才重建。
        try {
            if (field_4737 != null && field_4737 != bonesModel
                    && field_4737.parts != null && !field_4737.parts.isEmpty()) {
                bonesModel = field_4737;
                GeoStat.BONES = field_4737.parts.keySet().toArray(new String[0]);
            }
        } catch (Throwable ignored) {
        }
    }

    private static final boolean TEST = Boolean.getBoolean("twin.testcube");
    private static class_630 testRootCache;

    // 硬编码 1 格方块，只用来判定提交链是否通
    private static class_630 testRoot() {
        if (testRootCache != null) return testRootCache;
        java.util.ArrayList<class_630.class_628> cubes = new java.util.ArrayList<>();
        cubes.add(new class_630.class_628(0, 0, -8f, -16f, -8f, 16f, 16f, 16f,
                0f, 0f, 0f, false, 64f, 64f, java.util.EnumSet.allOf(class_2350.class)));
        java.util.ArrayList<class_630.class_628> cubes2 = new java.util.ArrayList<>();
        cubes2.add(new class_630.class_628(0, 0, 8f, -16f, -8f, 16f, 16f, 16f,
                0f, 0f, 0f, false, 64f, 64f, java.util.EnumSet.allOf(class_2350.class)));
        java.util.LinkedHashMap<String, class_630> kids = new java.util.LinkedHashMap<>();
        kids.put("a", new class_630(cubes, new java.util.LinkedHashMap<>()));
        kids.put("b", new class_630(cubes2, new java.util.LinkedHashMap<>()));
        testRootCache = new class_630(new java.util.ArrayList<>(), kids);
        return testRootCache;
    }

    @SuppressWarnings("unchecked")
    private static void dumpTree(class_630 p, String name, int depth, int[] budget) {
        if (p == null || budget[0] <= 0) return;
        try {
            List<?> cubes = (List<?>) fld(p, "field_3663");
            Map<String, class_630> kids = (Map<String, class_630>) fld(p, "field_3661");
            StringBuilder sb = new StringBuilder("  ");
            for (int i = 0; i < depth; i++) sb.append("  ");
            sb.append(name).append(" c=").append(cubes == null ? -2 : cubes.size())
              .append(" k=").append(kids == null ? -2 : kids.size())
              .append(" vis=").append(p.field_3665)
              .append(" piv=").append(p.field_3657).append(",").append(p.field_3656).append(",").append(p.field_3655)
              .append(" rot=").append(p.field_3654).append(",").append(p.field_3675).append(",").append(p.field_3674);
            if (cubes != null && !cubes.isEmpty()) {
                Object c0 = cubes.get(0);
                sb.append(" box=").append(fld(c0, "field_3645")).append(",").append(fld(c0, "field_3644")).append(",").append(fld(c0, "field_3643"))
                  .append("->").append(fld(c0, "field_3648")).append(",").append(fld(c0, "field_3647")).append(",").append(fld(c0, "field_3646"));
            }
            RLog.info(sb.toString());
            budget[0]--;
            if (kids != null) for (Map.Entry<String, class_630> e : kids.entrySet()) dumpTree(e.getValue(), e.getKey(), depth + 1, budget);
        } catch (Throwable t) {
            RLog.info("dump err " + t);
        }
    }

    static Object fld(Object o, String name) throws Exception {
        Class<?> c = o.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }
}
