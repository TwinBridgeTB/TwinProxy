package com.twinproxypatch.patch;

import com.twinproxypatch.PatchLog;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import javax.imageio.ImageIO;

/* EC 私有地图包接收口：收下来、按 mapId 叠画布、落盘、出 PNG。 */
public final class EcMapSink {

    /* 落盘上限，-Dtwinproxy.ecmap.max 可改 */
    private static final int DUMP_MAX = Integer.getInteger("twinproxy.ecmap.max", 64);

    /* EC 的 UI 地图一律 128×128 */
    private static final int MW = 128;
    private static final int MH = 128;

    /* 段结构：0x80 0x10 是 varint 2048，后跟 2048 字节 = 4 行 × 128 px 的 RGBA */
    private static final int SEG_LEN = 2048;
    private static final int SEG_STEP = 2050;
    private static final int SEG_ROWS = 4;
    private static final int PX = 4;

    /* 每隔多少包刷一次 PNG */
    private static final int FLUSH_EVERY = Integer.getInteger("twinproxy.ecmap.flush", 20);

    private static final AtomicInteger dumped = new AtomicInteger();
    private static final AtomicInteger packets = new AtomicInteger();
    private static final AtomicLong bytes = new AtomicLong();
    private static final AtomicInteger canvased = new AtomicInteger();

    /* mapId -> 画布（ARGB，初始全白） */
    private static final Map<Integer, int[]> canvases = new ConcurrentHashMap<>();
    /* 攒着待落 PNG 的 mapId */
    private static final Set<Integer> dirty = ConcurrentHashMap.newKeySet();

    /* 渲染器/外部接管点：拿到完整包体 */
    private static volatile Consumer<byte[]> hook;

    private EcMapSink() {
    }

    /* 关游戏时把还没刷的画布补出来；回了放就走了，不用开游戏 */
    static {
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                public void run() {
                    try {
                        flushAll();
                    } catch (Throwable ignored) {
                    }
                }
            }, "twinproxy-ecmap-flush"));
        } catch (Throwable ignored) {
        }
        String rp = System.getProperty("twinproxy.ecmap.replay");
        if (rp != null && !rp.isEmpty()) {
            try {
                final File d = new File(rp);
                Thread t = new Thread(new Runnable() {
                    public void run() {
                        replay(d);
                    }
                }, "twinproxy-ecmap-replay");
                t.setDaemon(true);
                t.start();
            } catch (Throwable t) {
                PatchLog.warn("ecmap: 回放线程起不来 " + t);
            }
        }
    }

    /** 把目录里抓好的包按名字顺序重放一遍，直接出画布 PNG */
    public static void replay(File dir) {
        if (dir == null || !dir.isDirectory()) {
            PatchLog.warn("ecmap: 回放目录不存在 " + dir);
            return;
        }
        File[] fs = dir.listFiles();
        if (fs == null || fs.length == 0) {
            PatchLog.warn("ecmap: 回放目录空的 " + dir);
            return;
        }
        java.util.List<File> bins = new java.util.ArrayList<File>();
        for (File f : fs) {
            if (f.isFile() && f.getName().endsWith(".bin"))
                bins.add(f);
        }
        java.util.Collections.sort(bins, new java.util.Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        PatchLog.info("ecmap: 开始回放 " + bins.size() + " 个包 <- " + dir.getAbsolutePath());
        for (File f : bins) {
            try {
                byte[] b = readAll(f);
                if (b != null)
                    accept(49, b);
            } catch (Throwable t) {
                PatchLog.warn("ecmap: 回放 " + f.getName() + " 失败 " + t);
            }
        }
        flushAll();
        PatchLog.info("ecmap: 回放结束，收 " + received() + " 包，出 " + canvasCount() + " 张画布");
    }

    private static byte[] readAll(File f) {
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0)
                    break;
                off += n;
            }
            return off == b.length ? b : java.util.Arrays.copyOf(b, off);
        } catch (Throwable t) {
            PatchLog.warn("ecmap: 读 " + f + " 失败 " + t);
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static void setConsumer(Consumer<byte[]> c) {
        hook = c;
    }

    public static String dir() {
        String env = System.getProperty("twinproxy.mapdump");
        if (env != null && !env.isEmpty())
            return env;
        String base = PatchLog.logDir();
        if (base == null || base.isEmpty())
            base = "logs";
        return base + "\\twinproxy_diag\\ecmap";
    }

    public static String canvasDir() {
        String env = System.getProperty("twinproxy.ecmap.out");
        if (env != null && !env.isEmpty())
            return env;
        return dir() + "\\canvas";
    }

    /** 收到一个 EC 私有地图包。netId 是 B 端看到的事件 id，body 是原始包体。 */
    public static void accept(int netId, byte[] body) {
        if (body == null || body.length == 0)
            return;
        /* 包解码器与 DataTranslator 都会调进来，同一个包挨着来两次，这里挡掉第二下 */
        if (isDup(body))
            return;
        int n = packets.incrementAndGet();
        long total = bytes.addAndGet(body.length);
        if (n <= 5 || n % 50 == 0)
            PatchLog.info("ecmap: 收 " + n + " 个，累计 " + total + " B，本次 " + body.length
                    + " head=" + hex(body, 16));
        if (hook != null) {
            try {
                hook.accept(body);
            } catch (Throwable t) {
                PatchLog.warn("ecmap: 消费失败 " + t);
            }
        }
        try {
            apply(body);
        } catch (Throwable t) {
            PatchLog.warn("ecmap: 叠画布失败 " + t);
        }
        if (dumped.get() < DUMP_MAX)
            dump(body);
        if (n % FLUSH_EVERY == 0)
            flushDirty();
    }

    public static int received() {
        return packets.get();
    }

    public static long receivedBytes() {
        return bytes.get();
    }

    public static int canvasCount() {
        return canvases.size();
    }

    /** 退出或手动触发时把所有画布落成 PNG。 */
    public static void flushAll() {
        for (Integer id : canvases.keySet())
            dirty.add(id);
        flushDirty();
    }

    /* ---------- 叠画布 ---------- */

    private static void apply(byte[] b) {
        if (b.length < 8)
            return;
        int mapId = intBE(b, 0);
        /* 负数是 EC 的 UI 画布；读出来不合理就换字节序再试一次 */
        if (mapId < -64 || mapId > 4096) {
            int alt = intLE(b, 0);
            if (alt >= -64 && alt <= 4096)
                mapId = alt;
            else
                return;
        }
        final int mid = mapId;
        int[] canvas = canvases.computeIfAbsent(mid, k -> {
            int[] c = new int[MW * MH];
            Arrays.fill(c, 0xFFFFFFFF);
            return c;
        });

        int row = 0;
        int i = 0;
        while (i + SEG_STEP <= b.length) {
            if ((b[i] & 0xFF) == 0x80 && (b[i + 1] & 0xFF) == 0x10) {
                int off = i + 2;
                for (int k = 0; k < SEG_ROWS; k++) {
                    int y = row + k;
                    if (y >= MH)
                        break;
                    int src = off + k * MW * PX;
                    int dst = y * MW;
                    /* 纯白行不覆盖，留给别的包填，避免后面的白把前面的图案刷掉 */
                    if (!hasInk(b, src, MW * PX))
                        continue;
                    for (int x = 0; x < MW; x++) {
                        int p = src + x * PX;
                        int r = b[p] & 0xFF;
                        int g = b[p + 1] & 0xFF;
                        int bl = b[p + 2] & 0xFF;
                        int a = b[p + 3] & 0xFF;
                        canvas[dst + x] = (a << 24) | (r << 16) | (g << 8) | bl;
                    }
                }
                row += SEG_ROWS;
                i = off + SEG_LEN;
                continue;
            }
            i++;
        }
        if (row > 0) {
            canvased.incrementAndGet();
            dirty.add(mid);
        }
    }

    private static void flushDirty() {
        if (dirty.isEmpty())
            return;
        File d = new File(canvasDir());
        if (!d.isDirectory() && !d.mkdirs()) {
            PatchLog.warn("ecmap: 建画布目录失败 " + d.getAbsolutePath());
            return;
        }
        for (Integer id : dirty.toArray(new Integer[0])) {
            int[] canvas = canvases.get(id);
            if (canvas == null) {
                dirty.remove(id);
                continue;
            }
            try {
                BufferedImage img = new BufferedImage(MW, MH, BufferedImage.TYPE_INT_ARGB);
                img.setRGB(0, 0, MW, MH, canvas, 0, MW);
                File f = new File(d, "canvas_" + id + ".png");
                ImageIO.write(img, "png", f);
                dirty.remove(id);
                PatchLog.info("ecmap: 画布 mapId=" + id + " -> " + f.getName()
                        + "（已叠 " + canvased.get() + " 个包）");
            } catch (Throwable t) {
                dirty.remove(id);
                PatchLog.warn("ecmap: 写画布 " + id + " 失败 " + t);
            }
        }
    }

    /* ---------- 落盘采样 ---------- */

    private static void dump(byte[] body) {
        try {
            File d = new File(dir());
            if (!d.isDirectory())
                d.mkdirs();
            int seq = dumped.incrementAndGet();
            File f = new File(d, "map_" + seq + "_" + body.length + ".bin");
            FileOutputStream os = new FileOutputStream(f);
            try {
                os.write(body);
            } finally {
                os.close();
            }
            PatchLog.info("ecmap: 采样 " + f.getName() + " -> " + d.getAbsolutePath());
        } catch (Throwable t) {
            PatchLog.warn("ecmap: 采样失败 " + t);
        }
    }

    /* ---------- 小工具 ---------- */

    private static volatile int dupKey;

    /** 紧挨着进来的两个同内容包，第二个挡掉：mixin 与 DataTranslator 各调一次 */
    private static boolean isDup(byte[] b) {
        int k = b.length;
        int n = Math.min(32, b.length);
        for (int i = 0; i < n; i++)
            k = k * 31 + (b[i] & 0xFF);
        for (int i = Math.max(0, b.length - 32); i < b.length; i++)
            k = k * 31 + (b[i] & 0xFF);
        if (k == dupKey) {
            dupKey = 0;
            return true;
        }
        dupKey = k;
        return false;
    }

    /** 这一行是不是有内容：非 255 字节超过 4 个就算有 */
    private static boolean hasInk(byte[] b, int off, int len) {
        int n = 0;
        for (int i = off; i < off + len; i++) {
            if ((b[i] & 0xFF) != 255 && ++n > 4)
                return true;
        }
        return false;
    }

    private static int intBE(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16)
                | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static int intLE(byte[] b, int o) {
        return ((b[o + 3] & 0xFF) << 24) | ((b[o + 2] & 0xFF) << 16)
                | ((b[o + 1] & 0xFF) << 8) | (b[o] & 0xFF);
    }

    private static String hex(byte[] b, int max) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(max, b.length);
        for (int i = 0; i < n; i++) {
            if (i > 0)
                sb.append(' ');
            int v = b[i] & 0xFF;
            if (v < 16)
                sb.append('0');
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }
}
