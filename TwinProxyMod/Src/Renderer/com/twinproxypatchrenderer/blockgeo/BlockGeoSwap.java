package com.twinproxypatchrenderer.blockgeo;

import com.twinproxypatchrenderer.RLog;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.class_1058;
import net.minecraft.class_1087;
import net.minecraft.class_10889;
import net.minecraft.class_2248;
import net.minecraft.class_2680;
import net.minecraft.class_5819;

// 模型分发处替换：自定义方块拿 A 端几何，其它原样
public final class BlockGeoSwap {

    // v1.3.3.2: 渲染线程与 sodium worker 会并发进 wrap()，裸数组/裸 HashMap 会踩坏
    private static final java.util.concurrent.atomic.AtomicReferenceArray<class_1087> BY_ID =
            new java.util.concurrent.atomic.AtomicReferenceArray<>(BlockGeo.ID_MAX + 2);
    private static final Map<String, class_1058> SPRITES = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean inited;
    private static volatile boolean dead;
    private static int hit, missNoGeo, missNoSprite, logged;

    private BlockGeoSwap() {
    }

    public static class_1087 wrap(class_2680 state, class_1087 orig) {
        if (dead)
            return null;
        try {
            if (!inited)
                init();
            if (!BlockGeo.loaded())
                return null;
            int id = class_2248.field_10651.method_10206(state);
            if (id < BlockGeo.ID_MIN || id > BlockGeo.ID_MAX)
                return null;
            class_1087 c = BY_ID.get(id);
            if (c != null)
                return c;
            BlockGeo.StateGeo geo = BlockGeo.get(id);
            if (geo == null || geo.all.isEmpty()) {
                missNoGeo++;
                return null;
            }
            Map<String, class_1058> sprites = resolveAll(geo);
            if (sprites.isEmpty())
                return null;
            class_1058 sp = sprites.get(geo.sprite);
            if (sp == null) sp = sprites.values().iterator().next();
            c = new GeoBlockModel(geo, sprites);
            BY_ID.set(id, c);
            hit++;
            if (!DUMPED)
                dumpOnce(orig, sp);
            scanProtrude(geo, id);
            if (logged < 12) {
                logged++;
                RLog.info("blockgeo: 接管 id=" + id + " 面=" + geo.all.size()
                        + " 贴图数=" + sprites.size() + " 名单=" + sprites.keySet());
            }
            return c;
        } catch (Throwable t) {
            if (logged < 20) {
                logged++;
                RLog.info("blockgeo: 替换失败 " + t);
            }
            return null;
        }
    }

    // 一次性：把原版 quad 的原始 UV 位打出来，判定 u/v 高低位与绝对/相对语义
    private static boolean DUMPED;

    private static void dumpOnce(class_1087 orig, class_1058 sp) {
        DUMPED = true;
        try {
            List<class_10889> parts = orig.method_68512(class_5819.method_43047());
            for (class_10889 p : parts) {
                for (net.minecraft.class_2350 d : net.minecraft.class_2350.values()) {
                    List<net.minecraft.class_777> qs = p.method_68509(d);
                    if (qs == null || qs.isEmpty())
                        continue;
                    net.minecraft.class_777 q = qs.get(0);
                    long l0 = q.method_76649(0);
                    float hi = Float.intBitsToFloat((int) (l0 >> 32));
                    float lo = Float.intBitsToFloat((int) l0);
                    RLog.info("blockgeo-dump: dir=" + d + " raw=" + l0 + " hi=" + hi + " lo=" + lo
                            + " pos=" + q.method_76648(0) + " sprite=" + nameOf(q.comp_3724())
                            + " | 我方sprite=" + nameOf(sp) + " spriteUV=" + spriteUV(sp));
                    return;
                }
            }
            RLog.info("blockgeo-dump: 原模型没有面");
        } catch (Throwable t) {
            RLog.info("blockgeo-dump: 失败 " + t);
        }
    }

    private static String spriteUV(class_1058 s) {
        try {
            java.lang.reflect.Method a = s.getClass().getMethod("method_4577");
            java.lang.reflect.Method b = s.getClass().getMethod("method_4593");
            java.lang.reflect.Method c = s.getClass().getMethod("method_4575");
            java.lang.reflect.Method d = s.getClass().getMethod("method_4594");
            return a.invoke(s) + "," + b.invoke(s) + "," + c.invoke(s) + "," + d.invoke(s);
        } catch (Throwable t) {
            return "?";
        }
    }

    // 顶点跑出方块空间的 quad 就是"凸出来"的部分，打一行留证
    private static int PROTRUDE_LOGGED;

    private static void scanProtrude(BlockGeo.StateGeo geo, int id) {
        if (PROTRUDE_LOGGED >= 20) return;
        try {
            for (Map.Entry<String, List<BlockGeo.Quad>> e : geo.byDir.entrySet()) {
                for (BlockGeo.Quad q : e.getValue()) {
                    float min = 9f, max = -9f;
                    for (int i = 0; i < 12; i++) {
                        float v = q.v[i];
                        if (v < min) min = v;
                        if (v > max) max = v;
                    }
                    if (min < -0.01f || max > 1.01f) {
                        PROTRUDE_LOGGED++;
                        RLog.info("blockgeo-凸出: id=" + id + " dir=" + e.getKey()
                                + " 范围=" + min + ".." + max + " sprite=" + q.sprite
                                + " 顶点=" + q.v[0] + "," + q.v[1] + "," + q.v[2]);
                        if (PROTRUDE_LOGGED >= 20) return;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    // 把这个状态用到的每张 sprite 都解出来；一张都取不到才放弃接管
    private static Map<String, class_1058> resolveAll(BlockGeo.StateGeo geo) {
        Map<String, class_1058> out = new java.util.LinkedHashMap<>();
        if (geo.spriteSet.isEmpty() && geo.sprite != null) geo.spriteSet.add(geo.sprite);
        for (String name : geo.spriteSet) {
            class_1058 sp = pickSprite(null, name);
            if (sp != null) out.put(name, sp);
        }
        return out;
    }

    // 只认名字严格对上的贴图；对不上就不接管，避免拿错图集位置画花屏
    private static class_1058 pickSprite(class_1087 orig, String want) {
        if (want == null)
            return null;
        class_1058 hit = SPRITES.get(want);
        if (hit == null) {
            hit = atlasSprite(want);
            if (hit != null)
                SPRITES.put(want, hit);
        }
        if (hit == null && missNoSprite < 12) {
            missNoSprite++;
            RLog.info("blockgeo: 图集没有贴图 " + want);
        }
        return hit;
    }

    // 按 A 端给的贴图名去 blocks 图集精确取，取到名字不符视为缺失
    private static Object ATLAS;
    private static java.lang.reflect.Method M_SPRITE;

    private static class_1058 atlasSprite(String name) {
        try {
            if (ATLAS == null) {
                net.minecraft.class_310 mc = net.minecraft.class_310.method_1551();
                if (mc == null)
                    return null;
                net.minecraft.class_1060 tm = mc.method_1531();
                Object atlasId = net.minecraft.class_2960.method_60655("minecraft", "textures/atlas/blocks.png");
                ATLAS = tm.method_4619((net.minecraft.class_2960) atlasId);
                if (ATLAS == null)
                    return null;
                for (java.lang.reflect.Method m : ATLAS.getClass().getMethods()) {
                    if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == net.minecraft.class_2960.class
                            && m.getReturnType() == class_1058.class) {
                        M_SPRITE = m;
                        break;
                    }
                }
                if (M_SPRITE == null) {
                    RLog.info("blockgeo: 图集没有取 sprite 的方法");
                    return null;
                }
            }
            Object sid = net.minecraft.class_2960.method_60654(name);
            class_1058 s = (class_1058) M_SPRITE.invoke(ATLAS, sid);
            if (s != null && name.equals(nameOf(s)))
                return s;
            return null;
        } catch (Throwable t) {
            RLog.info("blockgeo: 取贴图失败 " + name + " " + t);
            return null;
        }
    }

    // sprite 真名在 contents().name()，method_45852 给的是图集路径，拿它当名会全部撞车
    private static String nameOf(class_1058 s) {
        try {
            Object c = s.getClass().getMethod("contents").invoke(s);
            Object n = c.getClass().getMethod("name").invoke(c);
            return n == null ? null : n.toString();
        } catch (Throwable t) {
            try {
                Object id = s.getClass().getMethod("method_45852").invoke(s);
                return id == null ? null : id.toString();
            } catch (Throwable t2) {
                return null;
            }
        }
    }

    private static void init() {
        inited = true;
        File dir = findData();
        if (dir == null) {
            dead = true;
            RLog.info("blockgeo: 找不到数据目录，功能关闭");
            return;
        }
        BlockGeo.load(dir);
        RLog.info("blockgeo: 数据目录 " + dir.getAbsolutePath());
    }

    private static File findData() {
        List<File> cands = new ArrayList<>();
        // v1.3.3.2: 原来只认写死的本机实例路径，换机器/改实例名就静默关闭整个功能。
        // 顺序：显式属性 > 工作目录 > APPDATA > 本机开发目录兜底
        String prop = System.getProperty("twin.blockgeo.dir");
        if (prop != null && !prop.isEmpty())
            cands.add(new File(prop));
        String ud = System.getProperty("user.dir");
        if (ud != null)
            cands.add(new File(new File(ud), "twinproxy"));
        String appdata = System.getenv("APPDATA");
        if (appdata != null)
            cands.add(new File(appdata, "TwinProxy"));
        cands.add(new File("D:\\BHL\\.minecraft\\versions\\1.21.8NeoForge&1.21.11Fabric@Jar@DLL\\twinproxy"));
        for (File d : cands)
            if (new File(d, "block_geo.tsv").isFile())
                return d;
        return null;
    }

    public static String stat() {
        return "geo块=" + hit + " 无几何=" + missNoGeo + " 无贴图=" + missNoSprite
                + " 状态=" + BlockGeo.stateCount() + " 面=" + BlockGeo.quadCount();
    }
}
