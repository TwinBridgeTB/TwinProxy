package com.twinproxypatchrenderer.geo;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.twinproxypatchrenderer.RLog;
import net.minecraft.class_10201;
import net.minecraft.class_10442;
import net.minecraft.class_11697;
import net.minecraft.class_11786;
import net.minecraft.class_1297;
import net.minecraft.class_2960;
import net.minecraft.class_327;
import net.minecraft.class_330;
import net.minecraft.class_3300;
import net.minecraft.class_5599;
import net.minecraft.class_5617;
import net.minecraft.class_776;
import net.minecraft.class_898;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

// 63 个自定义实体 -> 各自的原版载体类型 + geo
public final class GeoEntityRegistry {

    public static final int MIN = 151;
    public static final int MAX = 213;

    private static final String[] TYPE_NAMES = {
        "axolotl", "allay", "armadillo", "bat", "bee", "bogged", "breeze",
        "camel", "cave_spider", "cod", "creaking", "dolphin", "donkey",
        "drowned", "elder_guardian", "endermite", "evoker", "fox", "frog",
        "ghast", "glow_squid", "goat", "guardian", "hoglin", "husk",
        "illusioner", "llama", "magma_cube", "mooshroom", "mule", "ocelot",
        "panda", "parrot", "phantom", "piglin", "piglin_brute", "pillager",
        "polar_bear", "pufferfish", "rabbit", "ravager", "salmon", "shulker",
        "silverfish", "skeleton_horse", "slime", "sniffer", "snow_golem",
        "squid", "stray", "strider", "tadpole", "trader_llama", "tropical_fish",
        "turtle", "vex", "vindicator", "wandering_trader", "warden", "witch",
        "wither_skeleton", "zoglin", "zombie_horse"
    };

    private static final Map<String, Integer> GEO_BY_TYPE = new HashMap<>();
    private static final Map<Integer, String> TYPE_BY_ID = new HashMap<>();
    private static final Map<Integer, Integer> ENTITY_TYPE = new ConcurrentHashMap<>();
    private static final Map<String, GeoRenderer> CACHE = new ConcurrentHashMap<>();
    private static final java.util.Set<String> SEEN = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final int FORCE = Integer.getInteger("twin.forcegeo", -1);
    /* 1.3.2.3: geo 缺失时的占位模型 id，优先读 Patch 的 geo.fallback */
    private static final int FALLBACK = resolveFallback();
    /* 1.3.2.3: 接管范围，优先读 Patch 的 geo.min/max */
    private static final int[] RANGE = resolveRange();
    private static final int GMIN = RANGE[0];
    private static final int GMAX = RANGE[1];

    private static int[] resolveRange() {
        try {
            Class<?> c = Class.forName("com.twinproxypatch.PatchConfig");
            Object cur = c.getField("CURRENT").get(null);
            if (cur != null) {
                Object g = cur.getClass().getField("geo").get(cur);
                if (g != null) {
                    int lo = (Integer) g.getClass().getField("min").get(g);
                    int hi = (Integer) g.getClass().getField("max").get(g);
                    if (lo <= hi) return new int[]{lo, hi};
                }
            }
        } catch (Throwable ignored) {
        }
        return new int[]{MIN, MAX};
    }

    private static int resolveFallback() {
        try {
            Class<?> c = Class.forName("com.twinproxypatch.PatchConfig");
            Object cur = c.getField("CURRENT").get(null);
            if (cur != null) {
                Object g = cur.getClass().getField("geo").get(cur);
                if (g != null)
                    return ((Integer) g.getClass().getField("fallback").get(g));
            }
        } catch (Throwable ignored) {
        }
        return 165;
    }

    static {
        for (int i = 0; i < TYPE_NAMES.length; i++) {
            int id = MIN + i;
            GEO_BY_TYPE.put(TYPE_NAMES[i].toUpperCase(Locale.ROOT), id);
            TYPE_BY_ID.put(id, TYPE_NAMES[i].toUpperCase(Locale.ROOT));
        }
    }

    private GeoEntityRegistry() {}

    public static String typeNameForOldId(int oldId) {
        return TYPE_BY_ID.get(oldId);
    }

    public static void recordSpawn(int entityId, int oldTypeId) {
        /* 1.3.2.3: 范围跟 Patch 的 geo.min/max 走，别一边放一边拒 */
        if (oldTypeId >= GMIN && oldTypeId <= GMAX) {
            ENTITY_TYPE.put(entityId, oldTypeId);
        }
    }

    public static void forget(int entityId) {
        ENTITY_TYPE.remove(entityId);
    }

    public static boolean isCustomType(int oldTypeId) {
        /* v1.3.6.5: 跟 recordSpawn 用同一个口径，配置改过 range 时别一个放一个拒 */
        return oldTypeId >= GMIN && oldTypeId <= GMAX;
    }

    // geo json 热重载：已缓存的渲染器换成新建的模型，返回换了几个
    public static int hotSwap(int id, GeoModel model) {
        int n = 0;
        for (GeoRenderer r : CACHE.values()) {
            try {
                GeoModel cur = r.current();
                if (cur != null && cur.animId == id) {
                    r.swapModel(model);
                    n++;
                }
            } catch (Throwable ignored) {
            }
        }
        return n;
    }

    public static GeoRenderer lookup(class_1297 entity, Object dispatcher) {
        if (entity == null) return null;
        int eid;
        try {
            eid = entity.method_5628();
        } catch (Throwable t) {
            return null;
        }
        Integer old = ENTITY_TYPE.get(eid);
        if (old != null) {
            GeoRenderer r = cachedOrBuild("id:" + old, old, dispatcher);
            if (r != null) return r;
            /* 1.3.2.3: Patch 登记过但 geo 资源缺失，用占位模型接管，不落回原版 */
            if (FALLBACK > 0 && entity instanceof net.minecraft.class_1309) {
                GeoRenderer f = cachedOrBuild("fallback:" + FALLBACK, FALLBACK, dispatcher);
                if (f != null) return f;
            }
        }
        String key;
        try {
            key = normalize(String.valueOf(entity.method_5864()));
        } catch (Throwable t) {
            return null;
        }
        // 单机调试：-Dtwin.forcegeo=151 把所有非玩家生物画成该 geo
        if (FORCE > 0 && entity instanceof net.minecraft.class_1309 && !"PLAYER".equals(key)) {
            return cachedOrBuild("force:" + FORCE, FORCE, dispatcher);
        }
        Integer byName = GEO_BY_TYPE.get(key);
        if (byName == null) {
            if (SEEN.add(key)) RLog.info("geoidx: 未命中类型 " + key + " eid=" + eid);
            return null;
        }
        GeoRenderer hit = cachedOrBuild(key, byName, dispatcher);
        if (hit != null) return hit;
        if (FALLBACK > 0 && entity instanceof net.minecraft.class_1309)
            return cachedOrBuild("fallback:" + FALLBACK, FALLBACK, dispatcher);
        return null;
    }

    private static GeoRenderer cachedOrBuild(String cacheKey, int id, Object dispatcher) {
        GeoRenderer cached = CACHE.get(cacheKey);
        if (cached != null) return cached;
        GeoRenderer built = build(cacheKey, id, dispatcher);
        if (built == null) {
            if (SEEN.add("fail:" + cacheKey)) RLog.info("geoidx: 构建失败 " + cacheKey);
            return null;
        }
        if (SEEN.add("ok:" + cacheKey)) RLog.info("geoidx: 建好 " + cacheKey + " id=" + id);
        GeoRenderer prev = CACHE.putIfAbsent(cacheKey, built);
        return prev != null ? prev : built;
    }

    private static String normalize(String raw) {
        String s = raw;
        int dot = s.lastIndexOf('.');
        if (dot >= 0) s = s.substring(dot + 1);
        int colon = s.lastIndexOf(':');
        if (colon >= 0) s = s.substring(colon + 1);
        int brace = s.indexOf('}');
        if (brace > 0) s = s.substring(0, brace);
        return s.trim().toUpperCase(Locale.ROOT);
    }

    // 按字段类型在 dispatcher 上反射取值，不写死字段名
    @SuppressWarnings("unchecked")
    private static class_5617.class_5618 makeCtx(Object dispatcher) throws Exception {
        class_898 disp = (class_898) dispatcher;
        Map<Class<?>, Object> byType = new HashMap<>();
        Object supplier5599 = null;
        for (Class<?> c = class_898.class; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                f.setAccessible(true);
                Class<?> t = f.getType();
                Object v = null;
                try {
                    if (t == Supplier.class) {
                        Object s = f.get(disp);
                        if (s instanceof Supplier) {
                            v = ((Supplier<?>) s).get();
                            if (v instanceof class_5599) { supplier5599 = v; continue; }
                        }
                        continue;
                    }
                    v = f.get(disp);
                } catch (Throwable ignored) {
                    continue;
                }
                if (v != null) byType.putIfAbsent(t, v);
            }
        }
        Object atlas = null;
        for (Map.Entry<Class<?>, Object> e : byType.entrySet()) {
            if (class_3300.class.isAssignableFrom(e.getKey()) || e.getValue() instanceof class_3300) {
                atlas = e.getValue();
                break;
            }
        }
        return new class_5617.class_5618(
                disp,
                (class_10442) byType.get(class_10442.class),
                (class_330) byType.get(class_330.class),
                (class_776) byType.get(class_776.class),
                atlas != null ? (class_3300) atlas : null,
                supplier5599 != null ? (class_5599) supplier5599 : (class_5599) byType.get(class_5599.class),
                (class_10201) byType.get(class_10201.class),
                (class_11697) byType.get(class_11697.class),
                (class_327) byType.get(class_327.class),
                (class_11786) byType.get(class_11786.class));
    }

    private static GeoRenderer build(String cacheKey, int id, Object dispatcher) {
        try {
            JsonObject geo;
            try (InputStream in = GeoEntityRegistry.class.getResourceAsStream("/assets/twinproxypatch/geo/" + id + ".json")) {
                if (in == null) return null;
                geo = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            }
            GeoModelBuilder.Result r = GeoModelBuilder.build(geo, false);
            GeoModel model = new GeoModel(r.root, r.parts, r.base, id);
            // 旧整块 uv 版本，只给同屏对照；构建失败不影响主模型
            GeoModel legacy = null;
            try {
                GeoModelBuilder.Result lr = GeoModelBuilder.build(geo, true);
                legacy = new GeoModel(lr.root, lr.parts, lr.base, id);
            } catch (Throwable t) {
                RLog.info("legacy 模型构建失败 " + cacheKey + " " + t);
            }
            class_2960 tex = class_2960.method_60654("twinproxypatch:textures/entity/" + id + ".png");
            class_5617.class_5618 ctx;
            try {
                ctx = makeCtx(dispatcher);
            } catch (Throwable t) {
                RLog.info("geodx: ctx 构造失败 " + t);
                return null;
            }
            float shadow = Math.min(1.2f, Math.max(0.2f, r.height * 0.5f));
            RLog.info("geo构建: " + cacheKey + " 高=" + String.format("%.2f", r.height) + " 缩放=" + String.format("%.3f", r.scale));
            return new GeoRenderer(ctx, model, tex, shadow, legacy);
        } catch (Throwable t) {
            RLog.info("geo构建异常: " + cacheKey + " " + t);
            return null;
        }
    }
}
