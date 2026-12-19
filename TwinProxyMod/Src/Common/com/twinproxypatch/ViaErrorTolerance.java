package com.twinproxypatch;

/* 强制开启 ViaFabricPlus 的"忽略包转换错误"设置。 */
public final class ViaErrorTolerance {

    private ViaErrorTolerance() {}

    /** 目标设置 index：1 = 忽略并提示（log + chat），2 = 仅 log（若选项存在） */
    private static final int TARGET_INDEX = 1;

    public static void forceIgnorePacketTranslationErrors() {
        try {
            Class<?> gsClass = Class.forName(
                "com.viaversion.viafabricplus.settings.impl.GeneralSettings");
            Object instance = gsClass.getField("INSTANCE").get(null);
            Object setting = gsClass.getField("ignorePacketTranslationErrors").get(instance);
            if (setting == null)
                return;
            // v1.5.3: 不硬编码 setter 名,遍历方法找"单个 int 参数"的 setter
            // （旧版叫 setIndex，新版可能叫 setValue/setMode），保证跨版本兼容。
            java.lang.reflect.Method setter = null;
            for (java.lang.reflect.Method m : setting.getClass().getMethods()) {
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length == 1 && pts[0] == int.class) {
                    setter = m;
                    break;
                }
            }
            java.lang.reflect.Method getter = null;
            // v1.0.7.5: getter 必须返回 int/Integer,旧逻辑只排除 getClass 前缀，
            // 可能匹配到返回 String/Boolean 的方法，下面 (Number) 强转抛
            // ClassCastException，设置被外层 catch 静默吞掉（Via 错误仍会断线）。
            for (java.lang.reflect.Method m : setting.getClass().getMethods()) {
                Class<?> rt = m.getReturnType();
                if (m.getParameterTypes().length == 0
                        && (rt == int.class || rt == Integer.class)) {
                    getter = m;
                    break;
                }
            }
            int before = getter != null
                ? ((Number) getter.invoke(setting)).intValue() : -1;
            if (setter == null) {
                PatchLog.info("ViaErrorTolerance: 未找到 int 参数 setter（保持用户手动设置）");
                return;
            }
            setter.invoke(setting, TARGET_INDEX);
            int after = getter != null
                ? ((Number) getter.invoke(setting)).intValue() : -1;
            PatchLog.info("ViaErrorTolerance: ignorePacketTranslationErrors " + before + " -> " + after);
        } catch (Throwable t) {
            // ViaFabricPlus 未加载/API 变动时不阻断游戏启动
            PatchLog.info("ViaErrorTolerance: 设置失败（不影响运行）: " + t);
        }
    }
}
