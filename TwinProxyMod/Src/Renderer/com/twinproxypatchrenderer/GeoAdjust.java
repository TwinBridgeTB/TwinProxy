package com.twinproxypatchrenderer;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.class_310;
import net.minecraft.class_4587;
import org.joml.Quaternionf;
import org.lwjgl.glfw.GLFW;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

// 游戏内调参：模型整体偏移/缩放/旋转，按 animId 存，落盘到 adjust/<id>.json
// 变换只挂在渲染矩阵上，不动原始 geo，删掉 json 即恢复
public final class GeoAdjust {

    // v1.2.8.8: 加 -Dtwin.adjustdir 覆盖，换机器不用改源码
    public static final File DIR = new File(System.getProperty("twin.adjustdir",
            "D:\\Administrator\\mc\\1.21.8injector\\TwinProxy\\Temp\\FenXiTemp\\adjust"));

    public static final class Tune {
        public float dx, dy, dz, scale = 1f, rx, ry, rz;
    }

    // 渲染线程读、客户端线程写，必须并发容器
    private static final Map<Integer, Tune> CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    // v1.2.8.8: 记每个 id 对应 json 的修改时间，手改文件后能自己重读
    private static final Map<Integer, Long> STAMP = new HashMap<>();
    private static final boolean[] DOWN = new boolean[512];
    private static long lastStat;

    private static volatile int target = -1;
    private static volatile String hint = "";

    private GeoAdjust() {}

    public static boolean active() {
        return GeoTune.ADJUST && target > 0;
    }

    public static int target() {
        return target;
    }

    public static String hint() {
        return hint;
    }

    // 渲染侧用：只读缓存，缺就跳过，避免在渲染线程里读盘
    public static void apply(class_4587 m, int id) {
        if (!GeoTune.ADJUST || id <= 0) return;
        Tune t = CACHE.get(id);
        if (t == null) return;
        if (t.dx != 0f || t.dy != 0f || t.dz != 0f) m.method_46416(t.dx, -t.dy, t.dz);
        if (t.scale != 1f) m.method_22905(t.scale, t.scale, t.scale);
        if (t.rx != 0f || t.ry != 0f || t.rz != 0f) {
            m.method_22907(new Quaternionf().rotationXYZ(
                    (float) Math.toRadians(t.rx),
                    (float) Math.toRadians(t.ry),
                    (float) Math.toRadians(t.rz)));
        }
    }

    public static Tune get(int id) {
        if (id <= 0) return null;
        Tune t = CACHE.get(id);
        if (t == null) {
            t = load(id);
            CACHE.put(id, t);
            STAMP.put(id, stampOf(id));
        }
        return t;
    }

    // v1.2.8.8: 每秒查一次目标 id 的 json 有没有被外部改过，改了整份重读。
    // 原来装进 CACHE 就再也不看盘，手改 adjust/<id>.json 必须重启游戏才生效。
    private static void refresh() {
        int id = target;
        if (id <= 0) return;
        long s = stampOf(id);
        Long old = STAMP.get(id);
        if (old != null && old.longValue() == s) return;
        Tune t = load(id);
        CACHE.put(id, t);
        STAMP.put(id, s);
        hint = "外部改动已重载 " + id;
        RLog.info("调参外部改动重载 " + id);
    }

    private static long stampOf(int id) {
        File f = new File(DIR, id + ".json");
        return f.isFile() ? f.lastModified() : 0L;
    }

    // 每帧一次，挂在 HUD 阶段
    public static void poll() {
        if (!GeoTune.ADJUST) return;
        try {
            class_310 mc = class_310.method_1551();
            if (mc == null || mc.field_1724 == null) return;
            long win = mc.method_22683().method_4490();
            if (win == 0L) return;

            if (edge(win, GLFW.GLFW_KEY_F7)) lock();
            // v1.2.8.7: 有界面（聊天框/背包/任意菜单）时不收方向键。
            // 原来没判，聊天时按方向键会顺手把模型调歪，还得手动 F6 归零。
            if (mc.field_1755 != null) return;
            if (target <= 0) return;

            long nowMs = System.currentTimeMillis();
            if (nowMs - lastStat > 1000L) {
                lastStat = nowMs;
                refresh();
            }

            Tune t = get(target);
            if (t == null) return;

            boolean sh = held(win, GLFW.GLFW_KEY_LEFT_SHIFT) || held(win, GLFW.GLFW_KEY_RIGHT_SHIFT);
            boolean ct = held(win, GLFW.GLFW_KEY_LEFT_CONTROL) || held(win, GLFW.GLFW_KEY_RIGHT_CONTROL);
            float st = sh ? 0.1f : 0.02f;

            if (ct) {
                // 旋转：方向键管 X/Y，翻页管 Z
                if (edge(win, GLFW.GLFW_KEY_UP)) rot(t, 'x', 5f);
                if (edge(win, GLFW.GLFW_KEY_DOWN)) rot(t, 'x', -5f);
                if (edge(win, GLFW.GLFW_KEY_LEFT)) rot(t, 'y', -5f);
                if (edge(win, GLFW.GLFW_KEY_RIGHT)) rot(t, 'y', 5f);
                if (edge(win, GLFW.GLFW_KEY_PAGE_UP)) rot(t, 'z', 5f);
                if (edge(win, GLFW.GLFW_KEY_PAGE_DOWN)) rot(t, 'z', -5f);
            } else if (sh) {
                if (edge(win, GLFW.GLFW_KEY_UP)) sc(t, 0.05f);
                if (edge(win, GLFW.GLFW_KEY_DOWN)) sc(t, -0.05f);
            } else {
                if (edge(win, GLFW.GLFW_KEY_UP)) { t.dy += st; hint = "dy " + f(t.dy); }
                if (edge(win, GLFW.GLFW_KEY_DOWN)) { t.dy -= st; hint = "dy " + f(t.dy); }
                if (edge(win, GLFW.GLFW_KEY_LEFT)) { t.dx -= st; hint = "dx " + f(t.dx); }
                if (edge(win, GLFW.GLFW_KEY_RIGHT)) { t.dx += st; hint = "dx " + f(t.dx); }
                if (edge(win, GLFW.GLFW_KEY_PAGE_UP)) { t.dz -= st; hint = "dz " + f(t.dz); }
                if (edge(win, GLFW.GLFW_KEY_PAGE_DOWN)) { t.dz += st; hint = "dz " + f(t.dz); }
            }

            if (edge(win, GLFW.GLFW_KEY_F6)) reset();
            if (edge(win, GLFW.GLFW_KEY_F8)) save();
        } catch (Throwable t) {
            RLog.info("调参轮询失败 " + t);
        }
    }

    private static void lock() {
        int id = GeoStat.LAST_ID;
        if (id <= 0) {
            hint = "还没有 geo 实体";
            return;
        }
        if (target == id) {
            target = -1;
            hint = "解锁 " + id;
        } else {
            target = id;
            get(id);
            hint = "锁定 " + id;
        }
        RLog.info("调参 " + hint + " 最近绘制=" + GeoStat.LAST_ID);
    }

    private static void rot(Tune t, char ax, float d) {
        if (ax == 'x') { t.rx += d; hint = "rx " + f(t.rx); }
        else if (ax == 'y') { t.ry += d; hint = "ry " + f(t.ry); }
        else { t.rz += d; hint = "rz " + f(t.rz); }
    }

    private static void sc(Tune t, float d) {
        t.scale = Math.max(0.2f, Math.min(3f, t.scale + d));
        hint = "scale " + f(t.scale);
    }

    private static void reset() {
        Tune t = get(target);
        if (t == null) return;
        t.dx = t.dy = t.dz = 0f;
        t.rx = t.ry = t.rz = 0f;
        t.scale = 1f;
        hint = "已归零 " + target;
    }

    public static void save() {
        Tune t = CACHE.get(target);
        if (t == null) return;
        try {
            DIR.mkdirs();
            String s = "{\"dx\":" + f(t.dx) + ",\"dy\":" + f(t.dy) + ",\"dz\":" + f(t.dz)
                    + ",\"scale\":" + f(t.scale) + ",\"rx\":" + f(t.rx)
                    + ",\"ry\":" + f(t.ry) + ",\"rz\":" + f(t.rz) + "}";
            Files.write(new File(DIR, target + ".json").toPath(), s.getBytes(StandardCharsets.UTF_8));
            STAMP.put(target, stampOf(target));
            hint = "已保存 " + target + ".json";
            RLog.info("调参落盘 " + target + " " + s);
        } catch (Throwable e) {
            hint = "保存失败";
            RLog.info("调参落盘失败 " + e);
        }
    }

    private static Tune load(int id) {
        Tune t = new Tune();
        try {
            File f = new File(DIR, id + ".json");
            if (!f.isFile()) return t;
            String raw = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            JsonObject o = JsonParser.parseString(raw).getAsJsonObject();
            if (o.has("dx")) t.dx = o.get("dx").getAsFloat();
            if (o.has("dy")) t.dy = o.get("dy").getAsFloat();
            if (o.has("dz")) t.dz = o.get("dz").getAsFloat();
            if (o.has("scale")) t.scale = o.get("scale").getAsFloat();
            if (o.has("rx")) t.rx = o.get("rx").getAsFloat();
            if (o.has("ry")) t.ry = o.get("ry").getAsFloat();
            if (o.has("rz")) t.rz = o.get("rz").getAsFloat();
            RLog.info("调参读入 " + id + " " + raw);
        } catch (Throwable e) {
            RLog.info("调参读取失败 " + id + " " + e);
        }
        return t;
    }

    private static String f(float v) {
        return String.format("%.2f", v);
    }

    private static boolean held(long win, int key) {
        return GLFW.glfwGetKey(win, key) == GLFW.GLFW_PRESS;
    }

    private static boolean edge(long win, int key) {
        if (key < 0 || key >= DOWN.length) return false;
        boolean now = held(win, key);
        boolean was = DOWN[key];
        DOWN[key] = now;
        return now && !was;
    }
}
