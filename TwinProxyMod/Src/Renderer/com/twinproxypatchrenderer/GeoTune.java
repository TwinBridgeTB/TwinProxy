package com.twinproxypatchrenderer;

// 功能开关：全部走 -D，第二个参数是默认值
public final class GeoTune {

    // 左上角面板
    public static final boolean HUD = on("twin.hud", true);
    // 骨骼线框（面板里描骨骼树）
    public static final boolean WIRE = on("twin.wire", false);
    // 贴图热重载
    public static final boolean TEXHOT = on("twin.texhot", true);
    // geo json 热重载
    public static final boolean GEOHOT = on("twin.geohot", true);
    // 新旧 UV 对照
    public static final boolean COMPARE = on("twin.compare", false);
    // 退回旧的整块 UV（只取 north 起点），用来对比改前改后
    public static final boolean UVLEGACY = on("twin.uvlegacy", false);
    // 游戏内调参（F7 锁定，方向键/翻页/Shift/Ctrl）
    public static final boolean ADJUST = on("twin.adjust", true);
    // 八角度快照（F10）
    public static final boolean SNAP = on("twin.snap", true);
    // 没有动画配置的模型给一个轻微呼吸摆动
    public static final boolean BREATHE = on("twin.breathe", true);

    private GeoTune() {}

    private static boolean on(String k, boolean d) {
        String v = System.getProperty(k);
        if (v == null || v.isEmpty()) return d;
        return !"0".equals(v) && !"false".equalsIgnoreCase(v);
    }
}
