package com.twinproxypatchrenderer;

import net.minecraft.class_1011;
import net.minecraft.class_1043;
import net.minecraft.class_1060;
import net.minecraft.class_2960;
import net.minecraft.class_310;

import java.io.File;
import java.io.FileInputStream;
import java.util.function.Supplier;

// 改 png 立刻生效：盯 textures/entity 目录 mtime，重建 DynamicTexture 覆盖原 id
// 只在渲染线程调用（poll 挂在 GeoRenderer 里）
public final class GeoTextureHot {

    public static final String DEFAULT_DIR =
            "D:\\Administrator\\mc\\1.21.8injector\\TwinProxy\\TwinProxyMod\\Src\\Renderer"
                    + "\\assets\\twinproxypatch\\textures\\entity";

    private static File dir;
    private static long lastMod;
    private static long lastCheck;

    private GeoTextureHot() {}

    public static void init() {
        String p = System.getProperty("twin.texdir", DEFAULT_DIR);
        dir = new File(p);
        if (!GeoTune.TEXHOT) {
            RLog.info("贴图热重载: 关闭");
            return;
        }
        RLog.info("贴图热重载: " + (dir.isDirectory() ? "开启 " + dir.getAbsolutePath() : "目录不存在 " + p));
    }

    public static void poll() {
        if (!GeoTune.TEXHOT || dir == null) return;
        long now = System.currentTimeMillis();
        if (now - lastCheck < 1000L) return;
        lastCheck = now;

        File[] fs = dir.listFiles();
        if (fs == null || fs.length == 0) return;

        long mod = 0L;
        for (File f : fs) {
            if (f.isFile()) {
                long m = f.lastModified();
                if (m > mod) mod = m;
            }
        }
        if (mod <= lastMod) return;
        boolean first = lastMod == 0L;
        lastMod = mod;
        if (first) return;

        int n = 0;
        for (File f : fs) {
            if (reload(f)) n++;
        }
        if (n > 0) {
            GeoStat.RELOAD.addAndGet(n);
            RLog.info("贴图热重载: 重载 " + n + " 张");
        }
    }

    private static boolean reload(File f) {
        String name = f.getName();
        if (!name.endsWith(".png")) return false;
        String base = name.substring(0, name.length() - 4);
        if (!base.matches("\\d+")) return false;
        try {
            class_310 mc = class_310.method_1551();
            if (mc == null) return false;
            class_1060 tm = mc.method_1531();
            if (tm == null) return false;
            class_2960 id = class_2960.method_60654("twinproxypatch:textures/entity/" + name);

            class_1011 img;
            try (FileInputStream in = new FileInputStream(f)) {
                img = class_1011.method_4309(in);
            }
            if (img == null) return false;
            Supplier<String> label = () -> "twin-hot-" + base;
            class_1043 tex = new class_1043(label, img);
            tm.method_4615(id);
            tm.method_4616(id, tex);
            GeoStat.LAST_TEX = name;
            return true;
        } catch (Throwable t) {
            RLog.info("贴图热重载失败 " + name + " " + t);
            return false;
        }
    }
}
