package com.twinproxypatchrenderer;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.twinproxypatchrenderer.geo.GeoEntityRegistry;
import com.twinproxypatchrenderer.geo.GeoModel;
import com.twinproxypatchrenderer.geo.GeoModelBuilder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

// 改 geo json 立刻重建模型：盯 geo 目录，按单个文件 mtime 判断谁变了
public final class GeoModelHot {

    public static final String DEFAULT_DIR =
            "D:\\Administrator\\mc\\1.21.8injector\\TwinProxy\\TwinProxyMod\\Src\\Renderer"
                    + "\\assets\\twinproxypatch\\geo";

    private static final Map<String, Long> MTIME = new HashMap<>();
    private static File dir;
    private static long lastCheck;

    private GeoModelHot() {}

    public static void init() {
        if (!GeoTune.GEOHOT) {
            RLog.info("geo 热重载: 关闭");
            return;
        }
        dir = new File(System.getProperty("twin.geodir", DEFAULT_DIR));
        if (!dir.isDirectory()) {
            RLog.info("geo 热重载: 目录不存在 " + dir);
            dir = null;
            return;
        }
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.isFile() && f.getName().endsWith(".json")) MTIME.put(f.getName(), f.lastModified());
            }
        }
        RLog.info("geo 热重载: 开启 " + dir.getAbsolutePath() + " 监听 " + MTIME.size() + " 个");
    }

    public static void poll() {
        if (!GeoTune.GEOHOT || dir == null) return;
        long now = System.currentTimeMillis();
        if (now - lastCheck < 1000L) return;
        lastCheck = now;

        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (!f.isFile()) continue;
            String name = f.getName();
            if (!name.endsWith(".json")) continue;
            long m = f.lastModified();
            Long old = MTIME.get(name);
            if (old == null) {
                MTIME.put(name, m);
                continue;
            }
            if (old == m) continue;
            MTIME.put(name, m);
            rebuild(f, name);
        }
    }

    private static void rebuild(File f, String name) {
        try {
            String idStr = name.substring(0, name.length() - 5);
            if (!idStr.matches("\\d+")) return;
            int id = Integer.parseInt(idStr);
            String raw = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            JsonObject geo = JsonParser.parseString(raw).getAsJsonObject();
            GeoModelBuilder.Result r = GeoModelBuilder.build(geo);
            GeoModel model = new GeoModel(r.root, r.parts, r.base, id);
            int n = GeoEntityRegistry.hotSwap(id, model);
            GeoStat.GEO_RELOAD.addAndGet(n > 0 ? 1 : 0);
            RLog.info("geo 热重载 " + name + " 高=" + String.format("%.2f", r.height)
                    + " perface=" + r.perFaceCubes + " 替换渲染器 " + n);
        } catch (Throwable t) {
            RLog.info("geo 热重载失败 " + name + " " + t);
        }
    }
}
