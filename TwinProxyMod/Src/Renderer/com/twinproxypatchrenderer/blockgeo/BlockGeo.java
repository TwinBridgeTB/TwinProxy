package com.twinproxypatchrenderer.blockgeo;

import com.twinproxypatchrenderer.RLog;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// A 端导出的方块几何：state id -> 按方向分组的四边形，UV 是 sprite 内相对值
public final class BlockGeo {

    public static final int ID_MIN = 27946;
    public static final int ID_MAX = 30130;

    public static final class Quad {
        public final float[] v = new float[12]; // x,y,z ×4
        public final float[] uv = new float[8]; // u,v ×4
        /** 这一面自己的贴图名。以前整状态只留一张，四个面全被贴成同一张，就是这里丢的 */
        public String sprite;
        /** 同名同位置叠了几层时，用层号做微小外扩，避免 z-fighting */
        public int layer;
        public Quad() {
        }
    }

    public static final class StateGeo {
        /** 兼容旧字段：状态里出现的第一张图 */
        public String sprite;
        /** 这个状态真正用到的全部贴图名，交给渲染侧一次性解析 */
        public final java.util.Set<String> spriteSet = new java.util.LinkedHashSet<>();
        public final Map<String, List<Quad>> byDir = new HashMap<>();
        public final List<Quad> all = new ArrayList<>();
    }

    private static volatile boolean loaded;
    private static final Map<Integer, StateGeo> BY_ID = new HashMap<>();
    private static int quadCount;
    private static int emptyStates;

    public static boolean loaded() {
        return loaded;
    }

    public static int quadCount() {
        return quadCount;
    }

    public static int stateCount() {
        return BY_ID.size();
    }

    public static StateGeo get(int id) {
        return BY_ID.get(id);
    }

    public static synchronized void load(File dir) {
        if (loaded)
            return;
        loaded = true;
        File f = new File(dir, "block_geo.tsv");
        if (!f.isFile()) {
            RLog.info("blockgeo: 没有 " + f.getAbsolutePath());
            return;
        }
        long t0 = System.currentTimeMillis();
        int lines = 0, bad = 0;
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8), 1 << 20)) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#')
                    continue;
                String[] p = line.split("\t");
                if (p.length < 8) {
                    bad++;
                    continue;
                }
                int id;
                try {
                    id = Integer.parseInt(p[0]);
                } catch (NumberFormatException e) {
                    bad++;
                    continue;
                }
                if (id < ID_MIN || id > ID_MAX)
                    continue;
                StateGeo sg = BY_ID.get(id);
                if (sg == null) {
                    sg = new StateGeo();
                    sg.sprite = p[3];
                    if (p[3] != null && !p[3].isEmpty()) sg.spriteSet.add(p[3]);
                    BY_ID.put(id, sg);
                }
                String dirName = p[2];
                Quad q = new Quad();
                q.sprite = (p[3] == null || p[3].isEmpty()) ? sg.sprite : p[3];
                q.layer = sg.all.size();
                if (q.sprite != null && !q.sprite.isEmpty()) sg.spriteSet.add(q.sprite);
                boolean ok = true;
                for (int i = 0; i < 4; i++) {
                    String[] c = p[4 + i].split(",");
                    if (c.length < 5) {
                        ok = false;
                        break;
                    }
                    try {
                        q.v[i * 3] = Float.parseFloat(c[0]);
                        q.v[i * 3 + 1] = Float.parseFloat(c[1]);
                        q.v[i * 3 + 2] = Float.parseFloat(c[2]);
                        q.uv[i * 2] = Float.parseFloat(c[3]);
                        q.uv[i * 2 + 1] = Float.parseFloat(c[4]);
                    } catch (NumberFormatException e) {
                        ok = false;
                        break;
                    }
                }
                if (!ok) {
                    bad++;
                    continue;
                }
                sg.all.add(q);
                List<Quad> lst = sg.byDir.get(dirName);
                if (lst == null) {
                    lst = new ArrayList<>();
                    sg.byDir.put(dirName, lst);
                }
                lst.add(q);
                quadCount++;
                lines++;
            }
        } catch (Throwable t) {
            RLog.info("blockgeo: 读取失败 " + t);
        }
        for (StateGeo sg : BY_ID.values())
            if (sg.all.isEmpty())
                emptyStates++;
        RLog.info("blockgeo: 状态=" + BY_ID.size() + " quad=" + quadCount + " 空=" + emptyStates
                + " 坏行=" + bad + " 用时=" + (System.currentTimeMillis() - t0) + "ms 行=" + lines);
    }
}
