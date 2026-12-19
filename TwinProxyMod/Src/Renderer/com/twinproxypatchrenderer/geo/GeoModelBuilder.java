package com.twinproxypatchrenderer.geo;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.twinproxypatchrenderer.RLog;
import net.minecraft.class_2350;
import net.minecraft.class_5603;
import net.minecraft.class_630;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

// bedrock geo -> ModelPart
// bedrock y 上、origin 取最小角；java 模型空间 y 下、0 是脚底
// 故 y = 模型高 - 原坐标，pivot 同口径
public final class GeoModelBuilder {

    private GeoModelBuilder() {}

    public static class Result {
        public class_630 root;
        public float height;
        public float scale = 1f;
        public Map<String, class_630> parts = new LinkedHashMap<>();
        // 每骨骼基准值：px,py,pz,rotX,rotY,rotZ
        public Map<String, float[]> base = new LinkedHashMap<>();
        public int perFaceCubes;
        public int rotatedCubes;
        public int rotSkipped;
    }

    private static final Set<class_2350> ALL_FACES = java.util.EnumSet.allOf(class_2350.class);

    // 面序：north east south west up down（bedrock 口径）
    private static final String[] FACE_NAMES = {"north", "east", "south", "west", "up", "down"};

    // 每个面配对的 Direction 照抄原版 Cube 构造器：z1->11043 x1->11039 z2->11035 x2->11034 y1->11033 y2->11036
    // v1.2.8.9: 原来按“north=11033”写死，实际这几个常量在 1.21.11 里是错位的，六面贴图整体串位
    private static final class_2350[] FACE_DIR = {
            class_2350.field_11043, // north  z1
            class_2350.field_11039, // east   x1
            class_2350.field_11035, // south  z2
            class_2350.field_11034, // west   x2
            class_2350.field_11033, // up     y1
            class_2350.field_11036  // down   y2
    };

    // 每面四角，顺序必须和原版一致：v0=(u2,v1) v1=(u1,v1) v2=(u1,v2) v3=(u2,v2)
    // 三元组 = x/y/z 取 min(0) 还是 max(1)
    private static final int[][][] FACE_QUAD = {
            {{1, 0, 0}, {0, 0, 0}, {0, 1, 0}, {1, 1, 0}}, // north
            {{0, 0, 0}, {0, 0, 1}, {0, 1, 1}, {0, 1, 0}}, // east
            {{0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1}}, // south
            {{1, 0, 1}, {1, 0, 0}, {1, 1, 0}, {1, 1, 1}}, // west
            {{1, 0, 1}, {0, 0, 1}, {0, 0, 0}, {1, 0, 0}}, // up
            {{1, 1, 0}, {0, 1, 0}, {0, 1, 1}, {1, 1, 1}}  // down
    };

    public static Result build(JsonObject geo) {
        return build(geo, com.twinproxypatchrenderer.GeoTune.UVLEGACY);
    }

    // legacy=true 时退回整块 uv，只用来做同屏对照
    public static Result build(JsonObject geo, boolean legacy) {
        float tw = 64f, th = 64f;
        float boundsH = 0f;
        if (geo.has("description")) {
            JsonObject d = geo.getAsJsonObject("description");
            if (d.has("texture_width")) tw = d.get("texture_width").getAsFloat();
            if (d.has("texture_height")) th = d.get("texture_height").getAsFloat();
            if (d.has("visible_bounds_height")) boundsH = d.get("visible_bounds_height").getAsFloat();
        }
        if (tw <= 0) tw = 64f;
        if (th <= 0) th = 64f;

        JsonArray bones = geo.has("bones") ? geo.getAsJsonArray("bones") : new JsonArray();

        // 原始最高点(单位 1/16 方块)，既是缩放基准也是 y 轴基准
        float rawTop = 0f;
        for (JsonElement e : bones) {
            JsonObject b = e.getAsJsonObject();
            if (!b.has("cubes")) continue;
            for (JsonElement ce : b.getAsJsonArray("cubes")) {
                JsonObject c = ce.getAsJsonObject();
                if (!c.has("origin") || !c.has("size")) continue;
                float yy = c.getAsJsonArray("origin").get(1).getAsFloat()
                        + c.getAsJsonArray("size").get(1).getAsFloat();
                if (yy > rawTop) rawTop = yy;
            }
        }
        float scale = 1f;
        if (boundsH > 0f && rawTop > 0f) {
            float ratio = (boundsH * 16f) / rawTop;
            // 只修偏小且幅度合理的情况，带武器/动画摆幅的 bounds 不可信
            if (ratio > 1.05f && ratio <= 1.6f) scale = ratio;
        }
        // 脚底对齐：模型最高点对应的 java y = 0 附近，其余向下展开
        float baseY = rawTop * scale;

        Map<String, ArrayList<JsonObject>> kids = new LinkedHashMap<>();
        for (JsonElement e : bones) {
            JsonObject b = e.getAsJsonObject();
            String par = b.has("parent") ? b.get("parent").getAsString() : "";
            kids.computeIfAbsent(par, k -> new ArrayList<>()).add(b);
        }

        Map<String, class_630> parts = new LinkedHashMap<>();
        Map<String, float[]> base = new LinkedHashMap<>();
        Result r = new Result();
        Map<String, class_630> rootKids = new LinkedHashMap<>();
        ArrayList<JsonObject> tops = kids.get("");
        int i = 0;
        if (tops != null) {
            for (JsonObject b : tops) {
                rootKids.put("b" + (i++), buildBone(b, kids, tw, th, scale, baseY, parts, base, r, legacy));
            }
        }
        r.root = new class_630(new ArrayList<>(), rootKids);
        r.scale = scale;
        r.height = rawTop * scale / 16f;
        r.parts = parts;
        r.base = base;
        return r;
    }

    private static class_630 buildBone(JsonObject bone, Map<String, ArrayList<JsonObject>> kids, float tw, float th,
                                       float s, float baseY, Map<String, class_630> parts,
                                       Map<String, float[]> base, Result r, boolean legacy) {
        ArrayList<class_630.class_628> cubes = new ArrayList<>();
        if (bone.has("cubes")) {
            for (JsonElement ce : bone.getAsJsonArray("cubes")) {
                class_630.class_628 c = cube(ce.getAsJsonObject(), tw, th, s, baseY, r, legacy);
                if (c != null) cubes.add(c);
            }
        }
        Map<String, class_630> children = new LinkedHashMap<>();
        String name = bone.has("name") ? bone.get("name").getAsString() : "";
        ArrayList<JsonObject> cs = kids.get(name);
        if (cs != null) {
            int i = 0;
            for (JsonObject k : cs) children.put("c" + (i++), buildBone(k, kids, tw, th, s, baseY, parts, base, r, legacy));
        }
        class_630 part = new class_630(cubes, children);

        float px = 0, py = 0, pz = 0;
        if (bone.has("pivot")) {
            JsonArray p = bone.getAsJsonArray("pivot");
            px = p.get(0).getAsFloat() * s;
            py = baseY - p.get(1).getAsFloat() * s;
            pz = p.get(2).getAsFloat() * s;
        }
        part.method_2851(px, py, pz);

        float rx = 0f, ry = 0f, rz = 0f;
        if (bone.has("rotation")) {
            JsonArray rr = bone.getAsJsonArray("rotation");
            rx = (float) Math.toRadians(-rr.get(0).getAsFloat());
            ry = (float) Math.toRadians(-rr.get(1).getAsFloat());
            rz = (float) Math.toRadians(rr.get(2).getAsFloat());
            part.method_41918(new class_5603(0f, 0f, 0f, rx, ry, rz, 1f, 1f, 1f));
        }
        if (!name.isEmpty()) {
            parts.put(name, part);
            base.put(name, new float[]{px, py, pz, rx, ry, rz});
        }
        return part;
    }

    private static class_630.class_628 cube(JsonObject c, float tw, float th, float s, float baseY,
                                            Result r, boolean legacy) {
        if (!c.has("origin") || !c.has("size")) return null;
        JsonArray o = c.getAsJsonArray("origin");
        JsonArray s2 = c.getAsJsonArray("size");
        float ox = o.get(0).getAsFloat() * s;
        float oy = o.get(1).getAsFloat() * s;
        float oz = o.get(2).getAsFloat() * s;
        float sx = s2.get(0).getAsFloat() * s;
        float sy = s2.get(1).getAsFloat() * s;
        float sz = s2.get(2).getAsFloat() * s;
        float grow = (c.has("inflate") ? c.get("inflate").getAsFloat() : 0f) * s;
        boolean mirror = c.has("mirror") && c.get("mirror").getAsBoolean();

        // 未 inflate 的原始像素尺寸，逐面 uv_size 缺省值按它算
        float rawX = s2.get(0).getAsFloat();
        float rawY = s2.get(1).getAsFloat();
        float rawZ = s2.get(2).getAsFloat();

        int u = 0, v = 0;
        float[][] faces = null;
        if (c.has("uv")) {
            JsonElement uv = c.get("uv");
            if (uv.isJsonArray()) {
                JsonArray a = uv.getAsJsonArray();
                if (a.size() >= 2) {
                    u = Math.round(a.get(0).getAsFloat());
                    v = Math.round(a.get(1).getAsFloat());
                }
            } else if (uv.isJsonObject()) {
                if (legacy) {
                    // 对照模式：退回只取一个面的起点当整块
                    JsonObject jo = uv.getAsJsonObject();
                    for (String face : FACE_NAMES) {
                        if (jo.has(face) && jo.getAsJsonObject(face).has("uv")) {
                            JsonArray a = jo.getAsJsonObject(face).getAsJsonArray("uv");
                            u = Math.round(a.get(0).getAsFloat());
                            v = Math.round(a.get(1).getAsFloat());
                            break;
                        }
                    }
                } else {
                    faces = readFaces(uv.getAsJsonObject(), rawX, rawY, rawZ);
                }
            }
        }

        // 容器 box 用未 inflate 的原始尺寸，grow 交给构造器，避免二次膨胀
        class_630.class_628 box = new class_630.class_628(u, v, ox, baseY - oy - sy, oz,
                sx, sy, sz, grow, grow, grow, mirror, tw, th, ALL_FACES);

        if (faces == null) {
            // 整块 uv：交给原版 Cube，box uv 它自己是对的
            // 带 cube 旋转的话原版 Cube 表达不了，退化成不转
            if (hasRotation(c)) {
                r.rotSkipped++;
            }
            return box;
        }

        float x1 = ox - grow;
        float x2 = ox + sx + grow;
        float y1 = baseY - oy - sy - grow;
        float y2 = baseY - oy + grow;
        float z1 = oz - grow;
        float z2 = oz + sz + grow;
        // mirror：顶点自己翻 x，Polygon 不再传 mirror，不然会翻两次
        if (mirror) {
            float t = x1;
            x1 = x2;
            x2 = t;
        }

        float[] rot = rot(c);
        boolean rotated = rot != null;
        if (rotated) r.rotatedCubes++;

        // 旋转原点：优先 cube 自带的 pivot，没有就取几何中心（bedrock 空间，1/16 单位）
        double[] piv;
        if (c.has("pivot")) {
            JsonArray p = c.getAsJsonArray("pivot");
            piv = new double[]{p.get(0).getAsDouble(), p.get(1).getAsDouble(), p.get(2).getAsDouble()};
        } else {
            piv = new double[]{
                    o.get(0).getAsDouble() + rawX / 2.0,
                    o.get(1).getAsDouble() + rawY / 2.0,
                    o.get(2).getAsDouble() + rawZ / 2.0};
        }

        float[] xs = {x1, x2};
        float[] ys = {y1, y2};
        float[] zs = {z1, z2};

        ArrayList<class_630.class_593> out = new ArrayList<>(6);
        for (int i = 0; i < 6; i++) {
            float[] f = faces[i];
            if (f == null) continue;
            int[][] q = FACE_QUAD[i];
            class_630.class_618[] vs = new class_630.class_618[4];
            for (int k = 0; k < 4; k++) {
                int[] w = q[k];
                float vx = xs[w[0]];
                float vy = ys[w[1]];
                float vz = zs[w[2]];
                if (rotated) {
                    double[] rp = rotate(vx, vy, vz, s, baseY, piv, rot);
                    vx = (float) rp[0];
                    vy = (float) rp[1];
                    vz = (float) rp[2];
                }
                vs[k] = new class_630.class_618(vx, vy, vz, 0f, 0f);
            }
            // 逐面 uv：u,v 为左上，w/h 为宽高；缺 uv_size 时按该面平面尺寸
            float uu = f[0], vv = f[1], ww = f[2], hh = f[3];
            out.add(new class_630.class_593(vs, uu, vv, uu + ww, vv + hh, tw, th, false, FACE_DIR[i]));
        }

        try {
            Field fld = class_630.class_628.class.getDeclaredField("field_3649");
            fld.setAccessible(true);
            fld.set(box, out.toArray(new class_630.class_593[0]));
            r.perFaceCubes++;
        } catch (Throwable t) {
            RLog.info("perface uv 失败 " + t);
        }
        return box;
    }

    private static boolean hasRotation(JsonObject c) {
        if (!c.has("rotation")) return false;
        JsonArray a = c.getAsJsonArray("rotation");
        for (JsonElement e : a) {
            if (Math.abs(e.getAsFloat()) > 1e-4f) return true;
        }
        return false;
    }

    // 返回 rx,ry,rz（角度），无旋转给 null
    private static float[] rot(JsonObject c) {
        if (!c.has("rotation")) return null;
        JsonArray a = c.getAsJsonArray("rotation");
        if (a.size() < 3) return null;
        float rx = a.get(0).getAsFloat(), ry = a.get(1).getAsFloat(), rz = a.get(2).getAsFloat();
        if (Math.abs(rx) < 1e-4f && Math.abs(ry) < 1e-4f && Math.abs(rz) < 1e-4f) return null;
        return new float[]{rx, ry, rz};
    }

    // 顶点在 bedrock 空间绕 pivot 转（Rz*Ry*Rx），再换回 java 模型空间
    private static double[] rotate(float vx, float vy, float vz, float s, float baseY,
                                   double[] piv, float[] rot) {
        double bx = vx / s, by = (baseY - vy) / s, bz = vz / s;
        bx -= piv[0];
        by -= piv[1];
        bz -= piv[2];

        double rx = Math.toRadians(rot[0]), ry = Math.toRadians(rot[1]), rz = Math.toRadians(rot[2]);
        // X
        double cy = Math.cos(rx), sy2 = Math.sin(rx);
        double ny = by * cy - bz * sy2;
        double nz = by * sy2 + bz * cy;
        by = ny;
        bz = nz;
        // Y
        cy = Math.cos(ry);
        sy2 = Math.sin(ry);
        double nx = bx * cy + bz * sy2;
        nz = -bx * sy2 + bz * cy;
        bx = nx;
        bz = nz;
        // Z
        cy = Math.cos(rz);
        sy2 = Math.sin(rz);
        nx = bx * cy - by * sy2;
        ny = bx * sy2 + by * cy;
        bx = nx;
        by = ny;

        bx += piv[0];
        by += piv[1];
        bz += piv[2];
        return new double[]{bx * s, baseY - by * s, bz * s};
    }

    // 返回 6 个面的 uv：u, v, w, h；缺面留 null
    private static float[][] readFaces(JsonObject uv, float rawX, float rawY, float rawZ) {
        float[][] out = new float[6][];
        for (int i = 0; i < 6; i++) {
            JsonElement fe = uv.get(FACE_NAMES[i]);
            if (fe == null || !fe.isJsonObject()) continue;
            JsonObject fo = fe.getAsJsonObject();
            if (!fo.has("uv")) continue;
            JsonArray a = fo.getAsJsonArray("uv");
            if (a.size() < 2) continue;
            float fu = a.get(0).getAsFloat();
            float fv = a.get(1).getAsFloat();
            float fw, fh;
            if (fo.has("uv_size")) {
                JsonArray z = fo.getAsJsonArray("uv_size");
                fw = z.get(0).getAsFloat();
                fh = z.get(1).getAsFloat();
            } else {
                // bedrock 规矩：没写 uv_size 就是该面平面的原始像素尺寸（未 inflate）
                switch (i) {
                    case 0: case 2: fw = rawX; fh = rawY; break; // north south
                    case 1: case 3: fw = rawZ; fh = rawY; break; // east west
                    default: fw = rawX; fh = rawZ; break;        // up down
                }
            }
            out[i] = new float[]{fu, fv, fw, fh};
        }
        return out;
    }
}
