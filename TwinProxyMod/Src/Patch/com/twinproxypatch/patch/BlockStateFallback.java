package com.twinproxypatch.patch;

import com.twinproxypatch.PatchLog;

/* v1.1.8.3: 方块状态表 + 泥土占位状态的反射缓存。 */
public final class BlockStateFallback {

    /** A 端 BedrockLoader 自定义方块状态 id 区间（来自 block_state_mappings.json） */
    public static final int CUSTOM_MIN = 27946;
    public static final int CUSTOM_MAX = 30130;

    private static volatile Object blockStateIds;
    private static volatile Object dirtState;
    private static volatile boolean initDone;
    private static volatile boolean initFailed;

    private static volatile boolean loggedSize;
    private static final java.util.concurrent.atomic.AtomicLong replaced =
            new java.util.concurrent.atomic.AtomicLong();

    private BlockStateFallback() {
    }

    private static void init() {
        if (initDone || initFailed)
            return;
        synchronized (BlockStateFallback.class) {
            if (initDone || initFailed)
                return;
            try {
                Class<?> blockCls = Class.forName("net.minecraft.class_2248");
                java.lang.reflect.Field f = blockCls.getField("field_10651");
                Object idMap = f.get(null);
                java.lang.reflect.Method sizeM = idMap.getClass().getMethod("method_10204");
                java.lang.reflect.Method getM = idMap.getClass().getMethod("method_10200", int.class);
                int n = (Integer) sizeM.invoke(idMap);
                Object dirt = null;
                // v1.2.8.9: 原来只扫前 256 条。方块状态表是几万条，泥土排在第 10 个方块、
                // 但状态 id 会随前序方块的多样状态往后推，256 是拍脑袋的上限，
                // 一旦泥土落在这个范围外，占位就静默失效（日志只写"未找到"）。
                // 全表扫一次，找到就退，只在初始化跑这一遍。
                for (int i = 0; i < n; i++) {
                    Object st = getM.invoke(idMap, i);
                    if (st == null)
                        continue;
                    if (String.valueOf(st).contains("minecraft:dirt}")) {
                        dirt = st;
                        break;
                    }
                }
                blockStateIds = idMap;
                dirtState = dirt;
                initDone = true;
                int dirtId = -1;
                if (dirt != null) {
                    try {
                        java.lang.reflect.Method getId = idMap.getClass().getMethod("method_10206", Object.class);
                        dirtId = (Integer) getId.invoke(idMap, dirt);
                    } catch (Throwable ignored) {
                    }
                }
                PatchLog.info("blockstate: 方块状态表 size=" + n + " 泥土占位="
                        + (dirt == null ? "未找到(回退原逻辑)" : ("id=" + dirtId)));
                dumpOnce();
            } catch (Throwable t) {
                initFailed = true;
                PatchLog.warn("blockstate: 反射初始化失败，占位不生效: " + t);
            }
        }
    }

    /** 方块状态表本体；用于和 byId 的 this 做身份比对 */
    public static Object blockStateIds() {
        init();
        return blockStateIds;
    }

    /** dirt 的 BlockState 对象；null 表示找不到，调用方应放行原逻辑 */
    public static Object dirtState() {
        init();
        return dirtState;
    }

    /** v1.3.1.18: 导出 B 端方块状态表，供 A→B 名字级重映射生成。首次启动写一次，已存在则跳过。 */
    private static void dumpOnce() {
        try {
            java.nio.file.Path out = com.twinproxypatch.PatchConfig.configFile()
                    .resolveSibling("b_block_states.txt");
            if (java.nio.file.Files.exists(out))
                return;
            java.lang.reflect.Method sizeM = blockStateIds.getClass().getMethod("method_10204");
            java.lang.reflect.Method getM = blockStateIds.getClass().getMethod("method_10200", int.class);
            int n = (Integer) sizeM.invoke(blockStateIds);
            StringBuilder sb = new StringBuilder(n * 56);
            sb.append("# B block state table size=").append(n).append('\n');
            for (int i = 0; i < n; i++) {
                Object st = getM.invoke(blockStateIds, i);
                sb.append(i).append('\t').append(String.valueOf(st)).append('\n');
            }
            java.nio.file.Files.write(out, sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            PatchLog.info("blockdump: 已导出 " + n + " 条 → " + out);
        } catch (Throwable t) {
            PatchLog.warn("blockdump: 失败 " + t);
        }
    }

    public static boolean inRange(int id) {
        return id >= CUSTOM_MIN && id <= CUSTOM_MAX;
    }

    public static void onReplaced(int id) {
        long c = replaced.incrementAndGet();
        if (c == 1 || c % 4096 == 0) {
            PatchLog.info("blockstate: 自定义方块 id " + id + " → 泥土，累计替换 " + c);
        }
    }
}
