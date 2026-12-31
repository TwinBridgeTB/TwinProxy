package com.twinproxypatch;

/* TwinProxyPatch v1.5.0 */
public final class TwinProxyPatch implements net.fabricmc.api.ClientModInitializer {

    // 兜底版本号；实际由构建脚本（build-agent.ps1 / build-fabric.ps1 按 -Version 写入）替换。
    public static final String VERSION = "1.3.6.7";

    // v1.0.8.1: 必须 public,Fabric Loader 0.20.0 反射 newInstance 时拒绝 private 构造器
    //（0.19.5 会 setAccessible，0.20.0 不再放行），否则游戏启动即崩
    public TwinProxyPatch() {
    }

    @Override
    public void onInitializeClient() {
        try {
            PatchConfig.load();
            PatchLog.init(PatchConfig.CURRENT != null ? PatchConfig.CURRENT.log.path : null);
            // v1.2.3.4: 声明"重连/断线界面归我",agent 那套 PatchCore 见到此标记就不再排重连
            PatchCore.setOwner("mod");
            PatchCore.markModPresent();
            PatchLog.info("【入口】TwinProxyPatch v" + VERSION + " 初始化（Fabric Mod）");
            PatchLog.info("【入口】配置: " + PatchConfig.configFile());
            // v1.2.0.10: 必须在注册表冻结前把 A 端自定义方块注册进 Blocks。
            // 惰性注册会在渲染线程解码区块时才触发，那时注册表已 freeze，必失败。
            try {
                com.twinproxypatch.patch.BlockRegistrar.stateFor(com.twinproxypatch.patch.BlockRegistrar.MIN_ID);
                PatchLog.info("【入口】自定义方块注册结果: 已注册 "
                        + com.twinproxypatch.patch.BlockRegistrar.registered()
                        + " 个，映射 " + com.twinproxypatch.patch.BlockRegistrar.mapped() + " 个状态 id");
            } catch (Throwable t) {
                PatchLog.warn("【入口】自定义方块注册异常: " + t);
            }
            // v1.2.3.8: 自定义方块贴图大量带 alpha（镂空石板、棋盘、栏杆），
            // 不显式注册渲染层就会按 solid 不透明渲染,透明区变黑、镂空被填死。
            // 1.21.11 的 Fabric 已把 BlockRenderLayerMap 并入 fabric-rendering-v1，
            // 这里走反射调用，避免编译期依赖 fabric-api。
            registerRenderLayers();
            // v1.1.7.2: Via 目标协议必须与网易端一致，入口先试一次（Via 异步未就绪时失败属正常，tick 会重试）
            PatchCore.ensureViaTarget(PatchCore.EXPECTED_PROTOCOL);
            // v1.5.0: 按配置弹出控制面板（功能开关 + 日志预览）
            if (PatchConfig.CURRENT != null && PatchConfig.CURRENT.gui != null
                    && PatchConfig.CURRENT.gui.autoShow) {
                PatchGui.open();
            }
        } catch (Throwable t) {
            // 初始化失败不拖垮游戏
            PatchLog.error("【入口】初始化失败: " + t);
            // v1.1.4.4: 打印完整堆栈,面板打不开（异常在 PatchGui.open 之前）时，
            // 只有堆栈能指明到底是哪个类在验证阶段失败。
            java.io.StringWriter sw = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(sw));
            for (String line : sw.toString().split("\n")) {
                PatchLog.error("  " + line.trim());
            }
        }
    }

    /* v1.2.3.8: 给所有已注册的自定义方块挂 cutout 渲染层。 */
    private static void registerRenderLayers() {
        try {
            java.util.List<Object> list = com.twinproxypatch.patch.BlockRegistrar.blocks();
            if (list.isEmpty()) {
                PatchLog.warn("【渲染层】没有已注册方块，跳过");
                return;
            }
            Class<?> mapCls = Class.forName("net.fabricmc.fabric.api.client.rendering.v1.BlockRenderLayerMap");
            // v1.2.4.4: Fabric API 0.141 起 BlockRenderLayerMap 改为全静态，INSTANCE 已移除。
            // 取不到就置 null，putBlock 若为静态则 invoke(null, ...) 一样成立。
            Object inst = null;
            try {
                inst = mapCls.getField("INSTANCE").get(null);
            } catch (Throwable ignored) {
            }
            // v1.2.5.1: 1.21.11 的 RenderType 已不固定叫 class_1921，硬编码必失败。
            // 改为从 BlockRenderLayerMap.putBlock 的第二个参数类型反推 RenderType 类。
            java.lang.reflect.Method put = null;
            for (java.lang.reflect.Method m : mapCls.getMethods()) {
                if ("putBlock".equals(m.getName()) && m.getParameterCount() == 2) {
                    put = m;
                    break;
                }
            }
            Class<?> rtCls = null;
            if (put != null) {
                rtCls = put.getParameterTypes()[1];
            } else {
                try {
                    rtCls = Class.forName("net.minecraft.class_1921");
                } catch (Throwable ignored) {
                }
            }
            if (rtCls == null) {
                PatchLog.warn("【渲染层】找不到 RenderType 类，放弃");
                return;
            }
            PatchLog.info("【渲染层】RenderType=" + rtCls.getName()
                    + "  putBlock=" + (put == null ? "无" : put.getDeclaringClass().getName()));

            // v1.3.2.4: 1.21.9 起 class_11515 变成枚举（SOLID/CUTOUT/TRANSLUCENT/TRIPWIRE），
            // 没有静态工厂，按常量名取。枚举 name 是字符串字面量，混淆改不掉。
            Object cutout = null;
            Object translucent = null;
            if (rtCls.isEnum()) {
                for (Object o : rtCls.getEnumConstants()) {
                    String n = ((Enum<?>) o).name();
                    if ("CUTOUT".equals(n)) {
                        cutout = o;
                    } else if ("TRANSLUCENT".equals(n)) {
                        translucent = o;
                    }
                }
            }
            if (cutout == null && translucent == null) {
                // 老版本兜底：按静态无参工厂找
                java.util.List<java.lang.reflect.Method> cands = new java.util.ArrayList<java.lang.reflect.Method>();
                for (java.lang.reflect.Method m : rtCls.getMethods()) {
                    if (java.lang.reflect.Modifier.isStatic(m.getModifiers())
                            && m.getParameterCount() == 0
                            && rtCls.isAssignableFrom(m.getReturnType())) {
                        cands.add(m);
                    }
                }
                for (java.lang.reflect.Method m : cands) {
                    try {
                        Object o = m.invoke(null);
                        if (o != null) {
                            cutout = o;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (cutout == null) {
                PatchLog.warn("【渲染层】取不到 CUTOUT，放弃");
                return;
            }
            if (put == null) {
                PatchLog.warn("【渲染层】BlockRenderLayerMap 上没有 putBlock，放弃");
                return;
            }
            boolean putStatic = java.lang.reflect.Modifier.isStatic(put.getModifiers());
            if (!putStatic && inst == null) {
                PatchLog.warn("【渲染层】putBlock 非静态且取不到 INSTANCE，放弃");
                return;
            }
            // 这 12 个模型 render_type 是 translucent（火把/蜡烛/吊灯/试剂架）
            java.util.Set<String> transNames = new java.util.HashSet<String>(java.util.Arrays.asList(
                    "easecation:lab_alarm_lamp",
                    "easecation:lab_reagent_shelf_east",
                    "easecation:lab_reagent_shelf_north",
                    "easecation:lab_reagent_shelf_south",
                    "easecation:lab_reagent_shelf_west",
                    "ec:dungeon_candle",
                    "ec:dungeon_candlestick",
                    "ec:dungeon_chandelier",
                    "ec:dungeon_lantern",
                    "ec:dungeon_torch",
                    "ec:golden_wall_mounted_torch",
                    "ec:iron_wall_mounted_torch"));
            if (translucent == null)
                transNames = java.util.Collections.emptySet();

            int ok = 0;
            int trans = 0;
            String lastErr = "";
            java.util.Map<String, Object> named = com.twinproxypatch.patch.BlockRegistrar.blocksByName();
            for (java.util.Map.Entry<String, Object> e : named.entrySet()) {
                Object layer = transNames.contains(e.getKey()) ? translucent : cutout;
                try {
                    put.invoke(inst, e.getValue(), layer);
                    ok++;
                    if (layer == translucent)
                        trans++;
                } catch (Throwable t) {
                    lastErr = String.valueOf(t);
                }
            }
            PatchLog.info("【渲染层】已为 " + ok + "/" + named.size() + " 个自定义方块设置渲染层（镂空 "
                    + (ok - trans) + " 透明 " + trans + "）"
                    + (ok < named.size() ? " 最后错误=" + lastErr : ""));
        } catch (Throwable t) {
            PatchLog.warn("【渲染层】注册失败: " + t);
        }
    }

    public static String runtimeVersion() {
        return VERSION;
    }
}