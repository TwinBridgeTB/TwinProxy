package com.twinproxypatchrenderer.blockgeo;

import com.twinproxypatchrenderer.RLog;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.joml.Vector3f;

import net.minecraft.class_1058;
import net.minecraft.class_10889;
import net.minecraft.class_2350;
import net.minecraft.class_777;

// 一个方块的几何块：按面方向吐 BakedQuad
// v1.3.3.8: 每个面用自己的 sprite（以前整状态共用一张，四面被贴成同一张图就是这里）
public class GeoBlockPart implements class_10889 {

    private static final boolean ABS = !"rel".equalsIgnoreCase(System.getProperty("twin.blockgeo.uv", "abs"));
    /** 只有顶点完全重复的叠层才微移，量级压到极小，正常模型部分一丝不动 */
    private static final float LAYER_EPS = 0.00001f;

    private final BlockGeo.StateGeo geo;
    /** sprite 名 -> 图集条目，由 BlockGeoSwap 一次性解析好传进来 */
    private final Map<String, class_1058> sprites;
    private final class_1058 fallback;
    private final Map<String, List<class_777>> cache = new ConcurrentHashMap<>();
    private final Map<class_1058, float[]> ranges = new ConcurrentHashMap<>();
    private volatile List<class_777> all;
    private int failed;

    public GeoBlockPart(BlockGeo.StateGeo geo, Map<String, class_1058> sprites) {
        this.geo = geo;
        this.sprites = sprites;
        this.fallback = firstSprite(sprites, geo.sprite);
    }

    private static class_1058 firstSprite(Map<String, class_1058> m, String prefer) {
        if (prefer != null) {
            class_1058 s = m.get(prefer);
            if (s != null) return s;
        }
        for (class_1058 s : m.values()) if (s != null) return s;
        return null;
    }

    private class_1058 spriteOf(BlockGeo.Quad q) {
        if (q.sprite != null) {
            class_1058 s = sprites.get(q.sprite);
            if (s != null) return s;
        }
        return fallback;
    }

    @Override
    public List<class_777> method_68509(class_2350 d) {
        if (d == null) {
            List<class_777> a = all;
            if (a == null) {
                a = new ArrayList<>(geo.all.size());
                for (String k : geo.byDir.keySet())
                    a.addAll(buildDir(k));
                all = a;
            }
            return a;
        }
        return buildDir(nameOf(d));
    }

    @Override
    public boolean comp_3751() {
        return true;
    }

    @Override
    public class_1058 comp_3752() {
        return fallback;
    }

    private List<class_777> buildDir(String k) {
        List<class_777> hit = cache.get(k);
        if (hit != null)
            return hit;
        List<BlockGeo.Quad> src = geo.byDir.get(k);
        List<class_777> out = new ArrayList<>(src == null ? 0 : src.size());
        if (src != null) {
            java.util.Map<String, Integer> seen = new java.util.HashMap<>();
            for (BlockGeo.Quad q : src) {
                try {
                    class_1058 sp = spriteOf(q);
                    if (sp == null) continue;
                    String fp = fingerprint(q);
                    Integer n = seen.get(fp);
                    int dup = n == null ? 0 : n;
                    seen.put(fp, dup + 1);
                    out.add(build(q, dirOf(k, q), sp, range(sp, q), dup));
                } catch (Throwable t) {
                    if (failed < 3) {
                        failed++;
                        RLog.info("blockgeo: 面构造失败 " + k + " " + t);
                    }
                }
            }
        }
        cache.put(k, out);
        return out;
    }

    private class_777 build(BlockGeo.Quad q, class_2350 d, class_1058 sp, float[] r, int dup) {
        // 只有同向同顶点的叠层才往外挪，避免把正常模型块推成凸起
        float off = dup <= 0 ? 0f : LAYER_EPS * Math.min(dup, 6);
        float ox = 0f, oy = 0f, oz = 0f;
        if (off != 0f) {
            if (d == class_2350.field_11036) oy = off;
            else if (d == class_2350.field_11033) oy = -off;
            else if (d == class_2350.field_11043) oz = -off;
            else if (d == class_2350.field_11035) oz = off;
            else if (d == class_2350.field_11039) ox = -off;
            else if (d == class_2350.field_11034) ox = off;
        }

        // A 端若给的是像素坐标（0~16），先归一成 0~1 再乘 sprite 范围，否则纹理整片跑偏
        float us = uvScale(q);
        Vector3f a = new Vector3f(q.v[0] + ox, q.v[1] + oy, q.v[2] + oz);
        Vector3f b = new Vector3f(q.v[3] + ox, q.v[4] + oy, q.v[5] + oz);
        Vector3f c = new Vector3f(q.v[6] + ox, q.v[7] + oy, q.v[8] + oz);
        Vector3f e = new Vector3f(q.v[9] + ox, q.v[10] + oy, q.v[11] + oz);
        return new class_777(a, b, c, e,
                uv(q.uv[0] * us, q.uv[1] * us, r), uv(q.uv[2] * us, q.uv[3] * us, r),
                uv(q.uv[4] * us, q.uv[5] * us, r), uv(q.uv[6] * us, q.uv[7] * us, r),
                -1, d, sp, true, 0);
    }

    /** uv 若是像素坐标就换算成 0~1；已经是 0~1 就原样 */
    private static float uvScale(BlockGeo.Quad q) {
        float mx = 0f;
        for (int i = 0; i < 8; i++) {
            float v = Math.abs(q.uv[i]);
            if (v > mx) mx = v;
        }
        if (mx > 16.5f) return 1f / 256f;   // 256 像素图
        if (mx > 1.5f) return 1f / 16f;     // 0~16 像素坐标
        return 1f;
    }

    /** 顶点指纹：坐标一致才算同一位置的叠层 */
    private static String fingerprint(BlockGeo.Quad q) {
        StringBuilder sb = new StringBuilder(96);
        for (int i = 0; i < 12; i++) {
            sb.append(Math.round(q.v[i] * 1000f)).append(',');
        }
        return sb.toString();
    }

    // A 端给的是 sprite 内相对 uv；B 端 quad 存的是图集绝对 uv，且 v 在高 32 位
    private static long uv(float ru, float rv, float[] r) {
        float u = ru, v = rv;
        if (ABS) {
            u = r[0] + ru * r[2];
            v = r[1] + rv * r[3];
        }
        return ((long) Float.floatToRawIntBits(v) << 32) | (Float.floatToRawIntBits(u) & 0xffffffffL);
    }

    private static boolean RANGE_LOGGED;
    private static int RANGE_LOGGED_N;
    private static int SLICED;

    /** 这一面的 uv 是不是 A 端给的整幅 0~1；是才需要按格子数切 */
    private static boolean isFullUv(BlockGeo.Quad q) {
        float mn = 9f, mx = -9f;
        for (int i = 0; i < 8; i++) {
            float v = q.uv[i];
            if (v < mn) mn = v;
            if (v > mx) mx = v;
        }
        return mn <= 0.02f && mx >= 0.98f;
    }

    // {minU, minV, dU, dV}，每张 sprite 各算各的
    // 与原版一致：uv 铺满整张 sprite，不裁不改比例（裁剪会歪掉用非正方图的面）
    private float[] range(class_1058 sp, BlockGeo.Quad q) {
        float[] cached = ranges.get(sp);
        if (cached != null) return cached;
        float[] r = REL;
        if (sp != null) {
            try {
                int w = sp.method_35806();
                int h = sp.method_35807();
                float u0 = sp.method_4577(), u1 = sp.method_4593();
                float v0 = sp.method_4575(), v1 = sp.method_4594();
                float dU = Math.abs(u1 - u0), dV = Math.abs(v1 - v0);
                float mnU = Math.min(u0, u1), mnV = Math.min(v0, v1);
                // 16x32 这类"两格高"的图：方块单面只该显示其中一格，铺满会竖直拉长
                if (w > 0 && h > 0 && h != w && q != null) {
                    int k = 0;
                    if (h > w && h % w == 0) k = h / w;
                    else if (w > h && w % h == 0) k = w / h;
                    if (k >= 2 && SLICED < 8) {
                        SLICED++;
                        RLog.info("blockgeo-nonsquare: " + sp.method_45852() + " " + w + "x" + h
                                + " 倍数=" + k + " 整幅=" + isFullUv(q) + " 不切，按原图铺");
                    }
                }
                r = new float[] { mnU, mnV, dU, dV };
                if (RANGE_LOGGED_N < 12) {
                    RANGE_LOGGED_N++;
                    RLog.info("blockgeo-sprite: " + sp.method_45852() + " " + w + "x" + h
                            + " u=" + mnU + ".." + (mnU + dU) + " v=" + mnV + ".." + (mnV + dV));
                }
            } catch (Throwable t) {
                r = REL;
                if (!RANGE_LOGGED) {
                    RANGE_LOGGED = true;
                    RLog.info("blockgeo: sprite 范围取不到 " + t);
                }
            }
        }
        ranges.put(sp, r);
        return r;
    }

    private static final float[] REL = new float[] { 0f, 0f, 1f, 1f };

    private static Method find(Object o, String... names) throws NoSuchMethodException {
        for (String n : names) {
            try {
                Method m = o.getClass().getMethod(n);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException(names[0]);
    }

    private static String nameOf(class_2350 d) {
        if (d == class_2350.field_11033) return "down";
        if (d == class_2350.field_11036) return "up";
        if (d == class_2350.field_11043) return "north";
        if (d == class_2350.field_11035) return "south";
        if (d == class_2350.field_11039) return "west";
        if (d == class_2350.field_11034) return "east";
        return "south";
    }

    /** 方向名先按名字认；认不出来就用顶点法线算，绝不再一股脑塞到同一个面 */
    private static class_2350 dirOf(String k, BlockGeo.Quad q) {
        if (k != null) {
            String n = k.trim();
            String l = n.toLowerCase(java.util.Locale.ROOT);
            if ("down".equals(l) || "bottom".equals(l) || "d".equals(l) || "-y".equals(l)) return class_2350.field_11033;
            if ("up".equals(l) || "top".equals(l) || "u".equals(l) || "+y".equals(l)) return class_2350.field_11036;
            if ("north".equals(l) || "n".equals(l) || "-z".equals(l)) return class_2350.field_11043;
            if ("south".equals(l) || "s".equals(l) || "+z".equals(l)) return class_2350.field_11035;
            if ("west".equals(l) || "w".equals(l) || "-x".equals(l)) return class_2350.field_11039;
            if ("east".equals(l) || "e".equals(l) || "+x".equals(l)) return class_2350.field_11034;
        }
        return byNormal(q);
    }

    /** 用 quad 的法线主轴判定朝向，名字写错也不会让整根柱子塌成一片 */
    private static class_2350 byNormal(BlockGeo.Quad q) {
        if (q == null) return class_2350.field_11036;
        float ax = q.v[3] - q.v[0], ay = q.v[4] - q.v[1], az = q.v[5] - q.v[2];
        float bx = q.v[6] - q.v[0], by = q.v[7] - q.v[1], bz = q.v[8] - q.v[2];
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float ax2 = Math.abs(nx), ay2 = Math.abs(ny), az2 = Math.abs(nz);
        if (ax2 >= ay2 && ax2 >= az2) return nx >= 0 ? class_2350.field_11034 : class_2350.field_11039;
        if (ay2 >= az2) return ny >= 0 ? class_2350.field_11036 : class_2350.field_11033;
        return nz >= 0 ? class_2350.field_11035 : class_2350.field_11043;
    }
}
