package com.twinproxypatchrenderer.geo;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.twinproxypatchrenderer.RLog;
import net.minecraft.class_5603;
import net.minecraft.class_630;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

// 正弦参数化的骨骼动画：每通道 = 基准 + 振幅*cos(2πft+相位)
public final class GeoAnim {

    private static final class Ch {
        final float[] c = new float[3];
        final float[] amp = new float[3];
        final float[] f = new float[3];
        final float[] ph = new float[3];
        float at(int axis, float t) {
            return c[axis] + amp[axis] * (float) Math.cos(2 * Math.PI * f[axis] * t + ph[axis]);
        }
    }

    private static final class Bone {
        Ch rot;
        Ch pos;
    }

    private static final class Clip {
        float len = 1f;
        final Map<String, Bone> bones = new LinkedHashMap<>();
    }

    private static volatile Map<Integer, Clip> ALL;
    private static final java.util.Set<Integer> LOGGED_ID = java.util.concurrent.ConcurrentHashMap.newKeySet();

    // 动画时钟：接管 wall clock，支持暂停与倍速
    private static double clock;
    private static long lastMs;
    private static volatile float speed = 1f;
    private static volatile boolean paused;
    private static final float[] SPEEDS = {0.1f, 0.25f, 0.5f, 1f, 2f};

    private GeoAnim() {}

    // 秒，沿可控时钟累加；暂停时停住
    static float now() {
        long ms = System.currentTimeMillis();
        if (lastMs == 0L) lastMs = ms;
        long d = ms - lastMs;
        lastMs = ms;
        if (!paused) clock += d / 1000.0 * speed;
        return (float) clock;
    }

    public static boolean paused() {
        return paused;
    }

    // 没有动画配置的模型，交给渲染侧的呼吸摆动
    public static boolean hasClip(int id) {
        return all().get(id) != null;
    }

    public static float speed() {
        return speed;
    }

    public static float phase() {
        return (float) clock;
    }

    public static void togglePause() {
        paused = !paused;
        RLog.info("动画 " + (paused ? "暂停于 " + String.format("%.2f", clock) + "s" : "继续"));
    }

    public static void nextSpeed() {
        int i = 0;
        for (int k = 0; k < SPEEDS.length; k++) {
            if (Math.abs(SPEEDS[k] - speed) < 1e-4f) { i = k; break; }
        }
        speed = SPEEDS[(i + 1) % SPEEDS.length];
        if (paused) paused = false;
        RLog.info("动画倍速 " + speed + "x");
    }

    private static Map<Integer, Clip> all() {
        Map<Integer, Clip> m = ALL;
        if (m != null) return m;
        synchronized (GeoAnim.class) {
            if (ALL != null) return ALL;
            m = new HashMap<>();
            try (InputStream in = GeoAnim.class.getResourceAsStream("/assets/twinproxypatch/anim/anim.json")) {
                if (in != null) {
                    JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                    for (Map.Entry<String, JsonElement> e : root.entrySet()) {
                        Clip c = new Clip();
                        JsonObject o = e.getValue().getAsJsonObject();
                        if (o.has("l")) c.len = Math.max(0.2f, o.get("l").getAsFloat());
                        if (o.has("b")) {
                            for (Map.Entry<String, JsonElement> be : o.getAsJsonObject("b").entrySet()) {
                                Bone b = new Bone();
                                JsonObject bo = be.getValue().getAsJsonObject();
                                if (bo.has("r")) b.rot = read(bo.getAsJsonArray("r"));
                                if (bo.has("p")) b.pos = read(bo.getAsJsonArray("p"));
                                c.bones.put(be.getKey(), b);
                            }
                        }
                        if (!c.bones.isEmpty()) {
                            // v1.2.8.7: key 不是数字会抛 NumberFormatException，
                            // 整个 try 一起挂掉，全部动画丢失。单条坏只丢那一条。
                            try {
                                m.put(Integer.parseInt(e.getKey()), c);
                            } catch (NumberFormatException bad) {
                                RLog.info("动画跳过非法 id: " + e.getKey());
                            }
                        }
                    }
                    RLog.info("动画载入: " + m.size() + " 个");
                }
            } catch (Throwable t) {
                RLog.info("动画载入失败: " + t);
            }
            ALL = m;
            return m;
        }
    }

    private static Ch read(JsonArray arr) {
        Ch c = new Ch();
        for (int i = 0; i < 3 && i < arr.size(); i++) {
            // v1.2.8.7: 少写一个数就 IndexOutOfBounds，会把整张动画表带崩（全模型静止）。
            // 单通道坏掉只跳过该通道，参数保留默认值。
            JsonElement el = arr.get(i);
            if (el == null || !el.isJsonArray()) continue;
            JsonArray a = el.getAsJsonArray();
            if (a.size() < 4) continue;
            c.c[i] = a.get(0).getAsFloat();
            c.amp[i] = a.get(1).getAsFloat();
            c.f[i] = a.get(2).getAsFloat();
            c.ph[i] = a.get(3).getAsFloat();
        }
        return c;
    }

    public static void apply(GeoModel model) {
        if (model == null) return;
        Clip clip = all().get(model.animId);
        if (clip == null) return;
        if (model.parts.isEmpty() || model.base.isEmpty()) {
            if (LOGGED_ID.size() < 12 && LOGGED_ID.add(-model.animId)) {
                RLog.info("动画跳过: id=" + model.animId + " 骨骼表为空");
            }
            return;
        }
        float t = now() % clip.len;
        int hit = 0, miss = 0;
        String missName = null;
        for (Map.Entry<String, Bone> e : clip.bones.entrySet()) {
            class_630 part = model.parts.get(e.getKey());
            float[] b = model.base.get(e.getKey());
            if (part == null || b == null) {
                miss++;
                if (missName == null) missName = e.getKey();
                continue;
            }
            hit++;
            Bone bone = e.getValue();
            if (bone.pos != null) {
                part.method_2851(
                        b[0] + bone.pos.at(0, t),
                        b[1] - bone.pos.at(1, t),
                        b[2] + bone.pos.at(2, t));
            }
            if (bone.rot != null) {
                float rx = b[3] + (float) Math.toRadians(-bone.rot.at(0, t));
                float ry = b[4] + (float) Math.toRadians(-bone.rot.at(1, t));
                float rz = b[5] + (float) Math.toRadians(bone.rot.at(2, t));
                part.method_41918(new class_5603(0f, 0f, 0f, rx, ry, rz, 1f, 1f, 1f));
            }
        }
        if (LOGGED_ID.size() < 12 && LOGGED_ID.add(model.animId)) {
            RLog.info("动画应用: id=" + model.animId + " 命中=" + hit + "/" + clip.bones.size()
                    + (miss > 0 ? " 缺骨骼=" + miss + " 首个=" + missName : ""));
        }
    }
}