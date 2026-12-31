package com.twinproxypatch.patch;

import com.twinproxypatch.PatchConfig;

/* Patch 到 Renderer 的单向通知。Renderer 是可选组件，Patch 不能硬依赖它，
   所以走反射：装了就叫它记一笔，没装就静默跳过。 */
public final class GeoBridge {

    private static volatile java.lang.reflect.Method RECORD;
    private static volatile java.lang.reflect.Method FORGET;
    private static volatile boolean ABSENT;

    private GeoBridge() {
    }

    /* 1.3.2.3: 范围走配置 geo.min/max，A 端自定义实体 tid 变了不用重编 */
    private static int[] range() {
        PatchConfig.GeoConfig g;
        try {
            PatchConfig c = PatchConfig.CURRENT;
            g = c != null ? c.geo : null;
        } catch (Throwable t) {
            g = null;
        }
        if (g == null)
            return new int[]{151, 213};
        return new int[]{g.min, g.max};
    }

    /* 范围内的实体 id 交给 Renderer 自绘 */
    public static boolean publishes(int oldTypeId) {
        int[] r = range();
        return oldTypeId >= r[0] && oldTypeId <= r[1];
    }

    public static void publishSpawn(int entityId, int oldTypeId) {
        if (!publishes(oldTypeId))
            return;
        try {
            java.lang.reflect.Method m = RECORD;
            if (m == null) {
                if (ABSENT)
                    return;
                Class<?> c;
                try {
                    c = Class.forName("com.twinproxypatchrenderer.geo.GeoEntityRegistry");
                } catch (ClassNotFoundException e) {
                    ABSENT = true;
                    return;
                }
                m = c.getMethod("recordSpawn", int.class, int.class);
                RECORD = m;
                FORGET = c.getMethod("forget", int.class);
            }
            m.invoke(null, entityId, oldTypeId);
        } catch (Throwable ignored) {
        }
    }

    /* 实体移除时清记录，避免 id 复用后串模型。1.3.2.3: forget 单独缓存，
       之前挂在 RECORD 上，RECORD 未初始化时直接 return，等于永远不清。 */
    public static void publishForget(int entityId) {
        try {
            java.lang.reflect.Method m = FORGET;
            if (m == null) {
                if (ABSENT)
                    return;
                Class<?> c;
                try {
                    c = Class.forName("com.twinproxypatchrenderer.geo.GeoEntityRegistry");
                } catch (ClassNotFoundException e) {
                    ABSENT = true;
                    return;
                }
                m = c.getMethod("forget", int.class);
                FORGET = m;
                if (RECORD == null)
                    RECORD = c.getMethod("recordSpawn", int.class, int.class);
            }
            m.invoke(null, entityId);
        } catch (Throwable ignored) {
        }
    }
}
