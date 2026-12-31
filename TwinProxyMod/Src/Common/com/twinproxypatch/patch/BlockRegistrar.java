package com.twinproxypatch.patch;

import com.twinproxypatch.PatchLog;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;

/* 把 A 端（网易 1.21.8 + BedrockLoader）的自定义方块真正注册进 B 端。 */
public final class BlockRegistrar {

    public static final int MIN_ID = 27946;
    public static final int MAX_ID = 30130;
    private static final int COUNT = MAX_ID - MIN_ID + 1;

    private static final Object[] states = new Object[COUNT];
    private static volatile boolean initDone;
    private static volatile boolean initFailed;
    private static volatile int registeredCount;
    private static volatile int mappedCount;

    /** v1.2.3.8: 注册出来的 Block 本体，供客户端注册渲染层（贴图带透明，必须按镂空渲染） */
    private static final java.util.List<Object> blockList = new java.util.ArrayList<>();

    /** v1.3.2.4: 方块名 → Block 本体，渲染层要按模型 render_type 分流 */
    private static final java.util.Map<String, Object> blockByName =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static java.util.List<Object> blocks() {
        return blockList;
    }

    public static java.util.Map<String, Object> blocksByName() {
        return blockByName;
    }

    private BlockRegistrar() {
    }

    /** A 端 state id → B 端已注册的 BlockState；未注册返回 null（调用方回退泥土） */
    public static Object stateFor(int id) {
        if (id < MIN_ID || id > MAX_ID)
            return null;
        if (!initDone && !initFailed)
            init();
        if (initFailed)
            return null;
        Object s = states[id - MIN_ID];
        return s;
    }

    public static int registered() {
        return registeredCount;
    }

    public static int mapped() {
        return mappedCount;
    }

    private static String[] splitBlocks(String text) {
        int p = text.indexOf("\"blocks\":[");
        if (p < 0)
            throw new IllegalStateException("custom_blocks.json 缺少 blocks 数组");
        int start = p + "\"blocks\":[".length();
        int end = text.lastIndexOf(']');
        if (end <= start)
            return new String[0];
        String body = text.substring(start, end);
        if (body.isEmpty())
            return new String[0];
        String[] raw = body.split("\",\"", -1);
        raw[0] = raw[0].replaceFirst("^\"", "");
        raw[raw.length - 1] = raw[raw.length - 1].replaceFirst("\"$", "");
        return raw;
    }

    private static void init() {
        synchronized (BlockRegistrar.class) {
            if (initDone || initFailed)
                return;
            try {
                Path file = Paths.get("config", "twinproxy", "custom_blocks.json");
                if (!Files.isRegularFile(file)) {
                    initFailed = true;
                    PatchLog.warn("blockreg: 未找到 " + file.toAbsolutePath()
                            + "，自定义方块不注册（继续泥土占位）");
                    return;
                }
                String[] names = splitBlocks(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));

                Class<?> registriesCls = Class.forName("net.minecraft.class_7923");
                Field blockField = registriesCls.getField("field_41175");
                Object blockRegistry = blockField.get(null);
                Class<?> registryCls = Class.forName("net.minecraft.class_2378");
                Class<?> idCls = Class.forName("net.minecraft.class_2960");
                Method idOf = idCls.getMethod("method_60654", String.class);
                Class<?> propsCls = Class.forName("net.minecraft.class_4970$class_2251");
                Method propsOf = propsCls.getMethod("method_9637");
                Method noOcclusionM = null, dynamicShapeM = null;
                try { noOcclusionM = propsCls.getMethod("method_9634"); } catch (Throwable ignored) {}   // noOcclusion()
                try { dynamicShapeM = propsCls.getMethod("method_22488"); } catch (Throwable ignored) {}   // dynamicShape()
                Class<?> blockCls = Class.forName("net.minecraft.class_2248");
                Constructor<?> blockCtor = blockCls.getConstructor(propsCls);
                Method register = registryCls.getMethod("method_10230", registryCls, idCls, Object.class);
                Method defaultState = blockCls.getMethod("method_9564");

                // v1.2.0.14: 1.21.11 的 Block 构造器强制要求 Properties 已经 setId，
                // 否则构造内部直接抛异常（实测 2185 个方块全 InvocationTargetException，
                // 日志里只看到包装类名看不到真因）。
                //   ResourceKey.createRegistryKey = class_5321.method_29180(Identifier)
                //   ResourceKey.create              = class_5321.method_29179(ResourceKey, Identifier)
                //   Properties.setId                = class_4970$class_2251.method_63500(ResourceKey)
                Class<?> keyCls = Class.forName("net.minecraft.class_5321");
                Method createRegistryKey = keyCls.getMethod("method_29180", idCls);
                Method createKey = keyCls.getMethod("method_29179", keyCls, idCls);
                Method setId = propsCls.getMethod("method_63500", keyCls);
                Object blockRegKey = createRegistryKey.invoke(null, idOf.invoke(null, "minecraft:block"));

                // v1.2.5.0: 方块有了，物品形式没有 , BlockItem 从未注册过，
                // 导致服务端下发的自定义物品在客户端落到 missing（快捷栏紫黑、手持洋红）。
                // 这里给每个 Block 配一个同名 BlockItem 注册进 ITEM 表。
                // 全部自适应反射：不写死方法名，换版本也不会整个挂掉。
                ItemCtx ctx = prepareItemCtx(registriesCls, registryCls, idCls, propsCls,
                        createRegistryKey, createKey, idOf, register);

                Map<String, Object> byName = new HashMap<>();
                int ok = 0, fail = 0, mapped = 0, itemOk = 0, itemFail = 0;
                for (int i = 0; i < names.length && i < COUNT; i++) {
                    String name = names[i];
                    if (name == null || name.isEmpty())
                        continue;
                    Object st = byName.get(name);
                    if (st == null) {
                        try {
                            Object idObj = idOf.invoke(null, name);
                            Object props = propsOf.invoke(null);
                            // v1.2.5.4: 自定义方块模型普遍超出 1 格（椅子 Y 到 32、路灯 32+），
                            // 默认 solid 的方块会让相邻方块剔除朝向它的面，高模型被"切开"。
                            // noOcclusion 关掉遮挡剔除，dynamicShape 让形状按实际模型算。
                            if (noOcclusionM != null) {
                                try { Object r = noOcclusionM.invoke(props); if (r != null) props = r; } catch (Throwable ignored) {}
                            }
                            // dynamicShape 会让形状按模型算，模型没烘出来时形状为空 -> 可以穿过去，
                            // 这里不再启用，保留默认整方块形状
                            // v1.2.1.5: 必须真把 key 塞进 Properties，否则 1.21.11 的
                            // Block 构造器内部直接抛（上一版只 get 了方法没 invoke，等于没改）
                            Object keyed = setId.invoke(props, createKey.invoke(null, blockRegKey, idObj));
                            if (keyed != null)
                                props = keyed;
                            Object block = new ShapedBlock((net.minecraft.class_4970.class_2251) props, shapeFor(name));
                            Object reg = register.invoke(null, blockRegistry, idObj, block);
                            if (reg == null) {
                                fail++;
                                continue;
                            }
                            st = defaultState.invoke(reg);
                            byName.put(name, st);
                            blockList.add(reg);
                            blockByName.put(name, reg);
                            ok++;

                            // v1.2.5.0: 同名 BlockItem；旋转变体只做方块，不给物品
                            if (ctx.ready && !name.matches(".*_r(90|180|270)$")) {
                                try {
                                    Object settings = ctx.newSettings();
                                    Object itemKey = createKey.invoke(null, ctx.regKey, idObj);
                                    if (ctx.setRegistryKey != null && itemKey != null)
                                        ctx.setRegistryKey.invoke(settings, itemKey);
                                    Object item = ctx.ctor.newInstance(reg, settings);
                                    Object reg2 = register.invoke(null, ctx.registry, idObj, item);
                                    if (reg2 != null)
                                        itemOk++;
                                    else
                                        itemFail++;
                                } catch (Throwable t) {
                                    itemFail++;
                                    if (itemFail <= 3) {
                                        Throwable root = t;
                                        while (root instanceof java.lang.reflect.InvocationTargetException
                                                && root.getCause() != null)
                                            root = root.getCause();
                                        PatchLog.warn("itemreg: 注册 " + name + " 失败: " + root);
                                    }
                                }
                            }
                        } catch (Throwable t) {
                            fail++;
                            if (fail <= 3) {
                                Throwable root = t;
                                while (root instanceof java.lang.reflect.InvocationTargetException
                                        && root.getCause() != null)
                                    root = root.getCause();
                                PatchLog.warn("blockreg: 注册 " + name + " 失败: " + root);
                            }
                            continue;
                        }
                    }
                    states[i] = st;
                    mapped++;
                }
                // 两端注册顺序不保证一致（A 2196 状态 / B 1582 方块，从 28106 起整体滑位），
                // 下标对齐只能命中小半个区间，这里再按 A 端映射表做名字+朝向对齐覆盖。
                applyNameMapping(byName);
                registeredCount = ok;
                mappedCount = mapped;
                initDone = true;
                PatchLog.info("blockreg: 已注册 " + ok + " 个自定义方块（失败 " + fail
                        + "），已映射 " + mapped + " 个状态 id；形状 模型="
                        + shapeFromModel + " 整块=" + shapeFallback);
                if (ctx.ready) {
                    PatchLog.info("itemreg: 已注册 " + itemOk + " 个 BlockItem（失败 " + itemFail
                            + "），ITEM 表大小 " + ctx.sizeBefore + " -> " + ctx.sizeAfter());
                    // v1.3.6.0: 方块物品之外，纯物品也补上，否则手持/物品栏就是紫黑 missing
                    ItemRegistrar.registerMissing(ctx, idOf, register, createKey);
                } else {
                    PatchLog.warn("itemreg: 物品注册表定位失败，" + ctx.reason);
                }
            } catch (Throwable t) {
                initFailed = true;
                PatchLog.warn("blockreg: 初始化失败，保持泥土占位: " + t);
            }
        }
    }

    /* 按 A 端 block_state_mappings.json 的 名字+朝向 对齐到 B 端方块，
       旋转变体在 B 端是独立方块（_r90/_r180/_r270）。 */
    private static void applyNameMapping(java.util.Map<String, Object> byName) {
        try {
            Path p = Paths.get("config", "twinproxy", "block_state_mappings.json");
            if (!Files.isRegularFile(p)) {
                Path alt = Paths.get(System.getProperty("user.home"),
                        "AppData", "Roaming", "TwinProxy", "block_state_mappings.json");
                if (Files.isRegularFile(alt))
                    p = alt;
                else {
                    PatchLog.warn("blockmap: 未找到 block_state_mappings.json，仅按下标对齐");
                    return;
                }
            }
            String txt = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            java.util.regex.Matcher mm = java.util.regex.Pattern.compile(
                    "\"([^\"\\[\\]]+?)(\\[[^\\]]*\\])?\"\\s*:\\s*\\{[^{}]*?\"target_java_state_id\"\\s*:\\s*(\\d+)")
                    .matcher(txt);
            int hit = 0, miss = 0;
            while (mm.find()) {
                int id = Integer.parseInt(mm.group(3));
                if (id < MIN_ID || id > MAX_ID)
                    continue;
                String base = mm.group(1);
                String props = mm.group(2) == null ? "" : mm.group(2);
                Object st = byName.get(base + suffixOf(props));
                if (st == null)
                    st = byName.get(base);
                if (st == null) {
                    // B 端没有这个方块（资源包里也没有），按 A 端自己的兜底方块画，
                    // 别再一律变泥土：art_* / trellis 在 A 端本来就是空气。
                    st = fallbackState(id);
                    if (st == null) {
                        miss++;
                        continue;
                    }
                }
                states[id - MIN_ID] = st;
                hit++;
            }
            PatchLog.info("blockmap: 名字级对齐命中 " + hit + "，未命中 " + miss);
        } catch (Throwable t) {
            PatchLog.warn("blockmap: 对齐失败 " + t);
        }
    }

    private static java.util.Map<Integer, String> FB_SPEC;
    private static boolean FB_WARNED;
    private static final java.util.Map<String, Object> FB_STATE = new java.util.concurrent.ConcurrentHashMap<>();

    /** A 端声明的 fallback_java_state（找不到就用泥土兜底由调用方决定） */
    private static Object fallbackState(int id) {
        try {
            if (FB_SPEC == null) {
                java.util.Map<Integer, String> m = new java.util.HashMap<>();
                Path p = Paths.get("config", "twinproxy", "block_state_mappings.json");
                if (!Files.isRegularFile(p))
                    p = Paths.get(System.getProperty("user.home"),
                            "AppData", "Roaming", "TwinProxy", "block_state_mappings.json");
                if (!Files.isRegularFile(p)) {
                    FB_SPEC = m;
                    return null;
                }
                String txt = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                java.util.regex.Matcher mm = java.util.regex.Pattern.compile(
                        "\"([^\"\\[\\]]+?)(\\[[^\\]]*\\])?\"\\s*:\\s*\\{[^{}]*?\"fallback_java_state\"\\s*:\\s*\"([^\"]+)\"")
                        .matcher(txt);
                // 同一 id 的兜底与 target id 分两趟取，靠 key 对上
                java.util.Map<String, String> byKey = new java.util.HashMap<>();
                while (mm.find())
                    byKey.put(mm.group(1) + (mm.group(2) == null ? "" : mm.group(2)), mm.group(3));
                java.util.regex.Matcher tm = java.util.regex.Pattern.compile(
                        "\"([^\"\\[\\]]+?)(\\[[^\\]]*\\])?\"\\s*:\\s*\\{[^{}]*?\"target_java_state_id\"\\s*:\\s*(\\d+)")
                        .matcher(txt);
                while (tm.find()) {
                    int sid = Integer.parseInt(tm.group(3));
                    String fb = byKey.get(tm.group(1) + (tm.group(2) == null ? "" : tm.group(2)));
                    if (fb != null)
                        m.put(sid, fb);
                }
                FB_SPEC = m;
            }
            String spec = FB_SPEC.get(id);
            if (spec == null)
                return null;
            String name = spec;
            int br = spec.indexOf('[');
            if (br > 0)
                name = spec.substring(0, br);
            Object cached = FB_STATE.get(name);
            if (cached != null)
                return cached;
            Class<?> registriesCls = Class.forName("net.minecraft.class_7923");
            Object reg = registriesCls.getField("field_41175").get(null);
            Class<?> idCls = Class.forName("net.minecraft.class_2960");
            Object rid = idCls.getMethod("method_60654", String.class).invoke(null, name);
            Object block = reg.getClass().getMethod("method_63535", idCls).invoke(reg, rid);
            if (block == null)
                return null;
            Object st = block.getClass().getMethod("method_9564").invoke(block);
            FB_STATE.put(name, st);
            return st;
        } catch (Throwable t) {
            if (!FB_WARNED) {
                FB_WARNED = true;
                PatchLog.warn("blockmap: fallback 查询失败 " + t);
            }
            return null;
        }
    }

    private static String suffixOf(String props) {
        if (props == null || props.isEmpty())
            return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:cardinal_direction|facing|direction|rotation)=(\\w+)").matcher(props);
        if (!m.find())
            return "";
        String v = m.group(1);
        if ("east".equals(v) || "90".equals(v))
            return "_r90";
        if ("south".equals(v) || "180".equals(v))
            return "_r180";
        if ("west".equals(v) || "270".equals(v))
            return "_r270";
        return "";
    }

    /* 1.21.11 的方块形状默认空（形状靠客户端烘模型），运行时注册的方块没有烘模型，
       这里按模型 JSON 的 elements 包围盒手写形状，保证碰撞箱存在 */
    static final class ShapedBlock extends net.minecraft.class_2248 {

        private final net.minecraft.class_265 shape;

        ShapedBlock(net.minecraft.class_4970.class_2251 props, net.minecraft.class_265 shape) {
            super(props);
            this.shape = shape;
        }

        @Override
        protected net.minecraft.class_265 method_9549(net.minecraft.class_2680 state,
                net.minecraft.class_1922 world, net.minecraft.class_2338 pos,
                net.minecraft.class_3726 ctx) {
            return shape;
        }

        @Override
        protected net.minecraft.class_265 method_9530(net.minecraft.class_2680 state,
                net.minecraft.class_1922 world, net.minecraft.class_2338 pos,
                net.minecraft.class_3726 ctx) {
            return shape;
        }
    }

    private static final String RP_ROOT = "resourcepacks/bedrock-loader-resource/assets";
    // 形状查询会从区块线程并发进来，必须并发容器
    private static final Map<String, net.minecraft.class_265> SHAPE_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, double[]> BOUNDS_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static int shapeFromModel;
    private static int shapeFallback;

    private static net.minecraft.class_265 fullCube() {
        return net.minecraft.class_259.method_1081(0, 0, 0, 1, 1, 1);
    }

    private static net.minecraft.class_265 shapeFor(String blockName) {
        String key = blockName.replaceAll("_r(90|180|270)$", "");
        net.minecraft.class_265 cached = SHAPE_CACHE.get(key);
        if (cached != null)
            return cached;
        net.minecraft.class_265 s;
        try {
            double[] bb = bounds(key);
            if (bb == null) {
                s = fullCube();
                shapeFallback++;
            } else {
                s = net.minecraft.class_259.method_1081(
                        bb[0] / 16.0, bb[1] / 16.0, bb[2] / 16.0,
                        bb[3] / 16.0, bb[4] / 16.0, bb[5] / 16.0);
                shapeFromModel++;
            }
        } catch (Throwable t) {
            s = fullCube();
            shapeFallback++;
        }
        SHAPE_CACHE.put(key, s);
        return s;
    }

    private static double[] bounds(String name) {
        double[] c = BOUNDS_CACHE.get(name);
        if (c != null)
            return c.length == 0 ? null : c;
        double[] out = null;
        try {
            String ns = "minecraft", path = name;
            int colon = name.indexOf(':');
            if (colon > 0) {
                ns = name.substring(0, colon);
                path = name.substring(colon + 1);
            }
            Path bs = Paths.get(RP_ROOT, ns, "blockstates", path + ".json");
            if (Files.isRegularFile(bs)) {
                String model = firstMatch(new String(Files.readAllBytes(bs), StandardCharsets.UTF_8),
                        "\"model\"\\s*:\\s*\"([^\"]+)\"");
                if (model != null)
                    out = modelBounds(model, 0);
            }
        } catch (Throwable ignored) {
        }
        BOUNDS_CACHE.put(name, out == null ? new double[0] : out);
        return out;
    }

    private static String firstMatch(String text, String regex) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(regex).matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static double[] modelBounds(String modelId, int depth) {
        if (modelId == null || depth > 6)
            return null;
        String ns = "minecraft", path = modelId;
        int colon = modelId.indexOf(':');
        if (colon > 0) {
            ns = modelId.substring(0, colon);
            path = modelId.substring(colon + 1);
        }
        Path f = Paths.get(RP_ROOT, ns, "models", path + ".json");
        if (!Files.isRegularFile(f))
            return null;
        String text;
        try {
            text = new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
        java.util.regex.Matcher em = java.util.regex.Pattern
                .compile("\"from\"\\s*:\\s*\\[\\s*(-?[0-9.]+)\\s*,\\s*(-?[0-9.]+)\\s*,\\s*(-?[0-9.]+)\\s*\\]")
                .matcher(text);
        java.util.regex.Matcher tm = java.util.regex.Pattern
                .compile("\"to\"\\s*:\\s*\\[\\s*(-?[0-9.]+)\\s*,\\s*(-?[0-9.]+)\\s*,\\s*(-?[0-9.]+)\\s*\\]")
                .matcher(text);
        double[] bb = null;
        while (em.find() && tm.find()) {
            double[] a = {d(em.group(1)), d(em.group(2)), d(em.group(3))};
            double[] b = {d(tm.group(1)), d(tm.group(2)), d(tm.group(3))};
            for (int i = 0; i < 3; i++) {
                double lo = Math.min(a[i], b[i]), hi = Math.max(a[i], b[i]);
                if (bb == null) {
                    bb = new double[]{lo, lo, lo, hi, hi, hi};
                } else {
                    bb[i] = Math.min(bb[i], lo);
                    bb[i + 3] = Math.max(bb[i + 3], hi);
                }
            }
        }
        if (bb != null) {
            for (int i = 0; i < 3; i++) {
                bb[i] = Math.max(0, Math.min(16, bb[i]));
                bb[i + 3] = Math.max(0, Math.min(16, bb[i + 3]));
            }
            if (bb[3] - bb[0] < 0.5 || bb[4] - bb[1] < 0.5 || bb[5] - bb[2] < 0.5)
                return null;
            return bb;
        }
        String parent = firstMatch(text, "\"parent\"\\s*:\\s*\"([^\"]+)\"");
        return parent == null ? null : modelBounds(parent, depth + 1);
    }

    private static double d(String s) {
        try {
            return Double.parseDouble(s);
        } catch (Throwable t) {
            return 0;
        }
    }

    /* v1.2.5.0: 物品注册上下文。全部自适应反射，任何一步探测失败都只降级成"不注册物品"， */
    /* v1.3.6.0: 改成包可见，给 ItemRegistrar 复用同一套探测结果（纯物品用 itemCtor） */
    static final class ItemCtx {
        final boolean ready;
        final String reason;
        final Object registry;
        final Object regKey;
        final Constructor<?> ctor;
        final Constructor<?> settingsCtor;
        final Method setRegistryKey;
        Constructor<?> itemCtor;
        int sizeBefore;
        private Method sizeMethod;

        ItemCtx(boolean ready, String reason, Object registry, Object regKey,
                Constructor<?> ctor, Constructor<?> settingsCtor, Method setRegistryKey) {
            this.ready = ready;
            this.reason = reason;
            this.registry = registry;
            this.regKey = regKey;
            this.ctor = ctor;
            this.settingsCtor = settingsCtor;
            this.setRegistryKey = setRegistryKey;
        }

        Object newSettings() throws Exception {
            return settingsCtor.newInstance();
        }

        int sizeAfter() {
            try {
                if (sizeMethod == null) {
                    for (Method m : registry.getClass().getMethods()) {
                        if (m.getParameterCount() == 0 && m.getReturnType() == int.class
                                && m.getName().toLowerCase().contains("size")) {
                            sizeMethod = m;
                            break;
                        }
                    }
                    if (sizeMethod == null) {
                        for (Method m : registry.getClass().getMethods()) {
                            if (m.getParameterCount() == 0 && m.getReturnType() == int.class) {
                                sizeMethod = m;
                                break;
                            }
                        }
                    }
                }
                return sizeMethod == null ? -1 : ((Integer) sizeMethod.invoke(registry)).intValue();
            } catch (Throwable t) {
                return -1;
            }
        }
    }

    /** 用 minecraft:stone 做探针，找出返回 Item 的那个 Registry 字段，即 Registries.ITEM */
    static Object findItemRegistry(Class<?> registriesCls, Class<?> registryCls,
            Class<?> idCls, Class<?> itemCls, Method idOf) {
        java.util.List<Method> gets = new java.util.ArrayList<>();
        for (Method m : registryCls.getMethods()) {
            if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == idCls)
                gets.add(m);
        }
        Object probe;
        try {
            probe = idOf.invoke(null, "minecraft:stone");
        } catch (Throwable t) {
            return null;
        }
        for (Field f : registriesCls.getFields()) {
            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()))
                continue;
            Object reg;
            try {
                reg = f.get(null);
            } catch (Throwable t) {
                continue;
            }
            if (reg == null || !registryCls.isInstance(reg))
                continue;
            for (Method g : gets) {
                try {
                    Object v = g.invoke(reg, probe);
                    if (v != null && itemCls.isInstance(v)) {
                        PatchLog.info("itemreg: ITEM 注册表字段 = " + f.getName()
                                + "（size=" + new ItemCtx(true, "ok", reg, null, null, null, null).sizeAfter() + "）");
                        return reg;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    static ItemCtx prepareItemCtx(Class<?> registriesCls, Class<?> registryCls, Class<?> idCls,
            Class<?> propsCls, Method createRegistryKey, Method createKey, Method idOf, Method register) {
        try {
            Class<?> itemCls = Class.forName("net.minecraft.class_1792");
            Class<?> blockCls = Class.forName("net.minecraft.class_2248");
            Object registry = findItemRegistry(registriesCls, registryCls, idCls, itemCls, idOf);
            if (registry == null)
                return new ItemCtx(false, "找不到 ITEM 注册表", null, null, null, null, null);
            Object regKey = createRegistryKey.invoke(null, idOf.invoke(null, "minecraft:item"));

            Class<?> settingsCls = Class.forName("net.minecraft.class_1792$class_1793");
            Class<?> blockItemCls = Class.forName("net.minecraft.class_1747");
            Constructor<?> ctor = null;
            for (Constructor<?> c : blockItemCls.getConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length == 2 && p[0].isAssignableFrom(blockCls) && settingsCls.isAssignableFrom(p[1])) {
                    ctor = c;
                    break;
                }
            }
            if (ctor == null)
                return new ItemCtx(false, "BlockItem 构造器签名不匹配", registry, regKey, null, null, null);

            Constructor<?> settingsCtor = null;
            try {
                settingsCtor = settingsCls.getDeclaredConstructor();
                settingsCtor.setAccessible(true);
            } catch (Throwable ignored) {
            }
            if (settingsCtor == null)
                return new ItemCtx(false, "Item.Settings 无参构造不可用", registry, regKey, ctor, null, null);

            Class<?> keyCls = Class.forName("net.minecraft.class_5321");
            java.util.List<Method> cands = new java.util.ArrayList<>();
            for (Method m : settingsCls.getMethods()) {
                if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == keyCls
                        && settingsCls.isAssignableFrom(m.getReturnType()))
                    cands.add(m);
            }
            // class_5321 有三个重载(唱片/乐器/物品)，泛型擦除后只能看泛型实参
            cands.sort((a, b) -> {
                int sa = a.getGenericParameterTypes()[0].getTypeName().contains("class_1792") ? 0 : 1;
                int sb = b.getGenericParameterTypes()[0].getTypeName().contains("class_1792") ? 0 : 1;
                return Integer.compare(sa, sb);
            });
            java.lang.reflect.Field keyField = null;
            try {
                keyField = settingsCls.getDeclaredField("field_54117");
                keyField.setAccessible(true);
            } catch (Throwable ignored) {
            }
            Method setKey = null;
            for (Method m : cands) {
                try {
                    Object probe = settingsCtor.newInstance();
                    m.invoke(probe, regKey);
                    if (keyField == null || keyField.get(probe) != null) {
                        setKey = m;
                        break;
                    }
                    PatchLog.warn("itemreg: 候选 " + m.getName() + " 未写入 key，跳过");
                } catch (Throwable ignored) {
                }
            }
            if (setKey == null) return new ItemCtx(false, "Item.Settings 无可用 registryKey 方法", registry, regKey, ctor, settingsCtor, null);

            ItemCtx ctx = new ItemCtx(true, "ok", registry, regKey, ctor, settingsCtor, setKey);
            ctx.sizeBefore = ctx.sizeAfter();
            // v1.3.6.0: 纯物品（枪 / 刷怪蛋 / 作物）没有 Block，BlockItem 那条路救不了，得用 Item(Settings)
            try {
                Constructor<?> ic = Class.forName("net.minecraft.class_1792").getDeclaredConstructor(settingsCls);
                ic.setAccessible(true);
                ctx.itemCtor = ic;
            } catch (Throwable t) {
                PatchLog.warn("itemreg: Item 构造器探测失败: " + t);
            }
            PatchLog.info("itemreg: 物品注册就绪，BlockItem=" + ctor.getName()
                    + " settings=" + settingsCtor.getName() + " registryKey=" + (setKey == null ? "缺失" : setKey.getName())
                    + " itemCtor=" + (ctx.itemCtor == null ? "缺失" : "ok"));
            return ctx;
        } catch (Throwable t) {
            return new ItemCtx(false, String.valueOf(t), null, null, null, null, null);
        }
    }
}
