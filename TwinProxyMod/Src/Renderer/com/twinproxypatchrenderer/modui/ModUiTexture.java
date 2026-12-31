package com.twinproxypatchrenderer.modui;

import net.minecraft.class_1011;
import net.minecraft.class_1043;
import net.minecraft.class_1060;
import net.minecraft.class_2960;
import net.minecraft.class_310;

import com.twinproxypatchrenderer.RLog;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * ModUI 纹理管理：缓存键 -> 磁盘 -> HTTP -> NativeImage 解码 -> 动态注册。
 *
 * 三层节流（跟 EC 官方 TextureUrlManager 同思路）：
 *   1. 下载固定 4 线程，daemon，不占游戏线程
 *   2. 每帧最多注册 3 张，别让 GPU 上传卡住渲染
 *   3. 同一个 cacheKey 只下一次
 *
 * 比官方多一层磁盘缓存：官方只有内存 HashMap，退出就清、下次重下；
 * 这里把原始字节落到 <游戏目录>/twinproxy/moduicache，按 cacheKey 命名，
 * 重启后直接读盘解码，不再走网络。
 *
 * 1.21.11 intermediary：
 *   class_1011 = NativeImage   method_49277(byte[]) = read, method_4307 = getWidth, method_4323 = getHeight
 *   class_1043 = NativeImageBackedTexture 构造 (Supplier<String>, class_1011)
 *   class_1060 = TextureManager  method_4616 = registerTexture, method_4615 = destroyTexture
 *   class_2960 = Identifier      method_60654(String) = of
 *   class_310  = MinecraftClient method_1551 = getInstance, method_1531 = getTextureManager, field_1697 = runDirectory
 */
public final class ModUiTexture {

    private static final int MAX_DOWNLOADS = 4;
    private static final int MAX_REGIST_PER_FRAME = 3;
    private static final int TIMEOUT_CONNECT = 8000;
    private static final int TIMEOUT_READ = 20000;
    private static final int MAX_BYTES = 8 * 1024 * 1024;

    /** 内存缓存：cacheKey -> 已注册 Identifier，LRU 淘汰最老的 */
    private static final Map<String, class_2960> CACHE =
            new LinkedHashMap<String, class_2960>(64, 0.75f, true);
    private static final int MAX_CACHED = 64;
    /** Identifier -> [w,h]，UV 子区域要按原图尺寸算 */
    private static final Map<class_2960, int[]> DIMS = new HashMap<>();
    /** 正在下载或排队中的 key，去重 */
    private static final Set<String> IN_FLIGHT = new HashSet<>();
    private static final ArrayDeque<Pending> QUEUE = new ArrayDeque<>();
    private static final Set<class_2960> REGISTERED = new HashSet<>();
    private static final Set<String> FAILED = new HashSet<>();

    /** 磁盘缓存上限：条目数与总字节，超了按最后访问时间删最老 */
    private static final int DISK_MAX_FILES = 512;
    private static final long DISK_MAX_BYTES = 256L * 1024 * 1024;
    private static File diskDir;
    private static boolean diskPruned;

    /** 会话代号，cleanup 后自增，用来丢弃上一次连接残留的下载结果 */
    private static volatile int generation;

    private static ExecutorService pool;
    private static int seq;

    private ModUiTexture() {}

    private static final class Pending {
        final String key;
        final class_1011 image;
        Pending(String k, class_1011 i) { key = k; image = i; }
    }

    private static ExecutorService pool() {
        if (pool == null) {
            pool = Executors.newFixedThreadPool(MAX_DOWNLOADS, r -> {
                Thread t = new Thread(r, "TwinProxy-ModUiTex");
                t.setDaemon(true);
                return t;
            });
        }
        return pool;
    }

    /**
     * 官方口径的键推导：有 textureTmpFile 就用它，否则取 url 最后一段，
     * 把 ? & 换成下划线，没扩展名补 .png。不截断 query —— 官方是替换不是截断。
     */
    public static String deriveCacheKey(String url, String tmpFile) {
        if (tmpFile != null && !tmpFile.isEmpty()) return tmpFile;
        if (url == null || url.isEmpty()) return null;
        int slash = url.lastIndexOf('/');
        String name = slash >= 0 ? url.substring(slash + 1) : url;
        name = name.replace('?', '_').replace('&', '_');
        if (!name.contains(".")) name += ".png";
        return name;
    }

    /**
     * 取纹理。渲染线程调用：命中立即返回，未命中触发加载并返回 null（下一帧再来）。
     */
    public static class_2960 get(String url, String cacheKey) {
        String key = (cacheKey != null && !cacheKey.isEmpty()) ? cacheKey : deriveCacheKey(url, null);
        if (key == null) return null;

        class_2960 hit = CACHE.get(key);
        if (hit != null) return hit;
        if (FAILED.contains(key)) return null;
        if (IN_FLIGHT.contains(key)) return null;

        IN_FLIGHT.add(key);
        final String fk = key;
        final String fu = url;
        final int gen = generation;
        try {
            pool().submit(() -> {
                class_1011 img = null;
                try {
                    byte[] bytes = diskLoad(fk);
                    if (bytes == null || bytes.length == 0) {
                        bytes = fetch(fu);
                        if (bytes == null || bytes.length == 0) throw new RuntimeException("响应为空");
                        diskSave(fk, bytes);
                    }
                    img = class_1011.method_49277(bytes);
                } catch (Throwable t) {
                    if (img != null) {
                        try { img.close(); } catch (Throwable ignored) {}
                    }
                    IN_FLIGHT.remove(fk);
                    if (gen != generation) return;
                    FAILED.add(fk);
                    RLog.info("[ModUI] 纹理加载失败 " + fu);
                    return;
                }
                final class_1011 ready = img;
                class_310 mc = class_310.method_1551();
                if (mc != null) {
                    mc.execute(() -> {
                        // 上一次连接残留的图直接丢，别注册进新会话
                        if (gen != generation) {
                            try { ready.close(); } catch (Throwable ignored) {}
                            return;
                        }
                        QUEUE.add(new Pending(fk, ready));
                    });
                } else {
                    ready.close();
                    IN_FLIGHT.remove(fk);
                }
            });
        } catch (Throwable t) {
            IN_FLIGHT.remove(key);
            FAILED.add(key);
        }
        return null;
    }

    /** 每帧调一次，限量把加载好的图注册进 TextureManager。 */
    public static void tick() {
        if (QUEUE.isEmpty()) return;
        class_310 mc = class_310.method_1551();
        if (mc == null) return;
        class_1060 tm = mc.method_1531();
        if (tm == null) return;

        pruneDiskOnce();

        int n = 0;
        while (!QUEUE.isEmpty() && n < MAX_REGIST_PER_FRAME) {
            Pending p = QUEUE.poll();
            class_2960 id = null;
            try {
                final class_2960 nid = class_2960.method_60654("twinproxy_modui/" + sanitize(p.key) + "_" + (seq++));
                id = nid;
                class_1043 tex = new class_1043(() -> nid.toString(), p.image);
                tm.method_4616(nid, tex);
                CACHE.put(p.key, nid);
                DIMS.put(nid, new int[]{p.image.method_4307(), p.image.method_4323()});
                REGISTERED.add(nid);
                evictIfNeeded(tm);
            } catch (Throwable t) {
                if (id != null) FAILED.add(p.key);
                try { p.image.close(); } catch (Throwable ignored) {}
                RLog.info("[ModUI] 纹理注册失败 " + p.key);
            } finally {
                IN_FLIGHT.remove(p.key);
            }
            n++;
        }
    }

    private static void evictIfNeeded(class_1060 tm) {
        if (CACHE.size() <= MAX_CACHED) return;
        java.util.Iterator<Map.Entry<String, class_2960>> it = CACHE.entrySet().iterator();
        while (CACHE.size() > MAX_CACHED && it.hasNext()) {
            Map.Entry<String, class_2960> e = it.next();
            class_2960 old = e.getValue();
            it.remove();
            DIMS.remove(old);
            REGISTERED.remove(old);
            try { tm.method_4615(old); } catch (Throwable ignored) {}
        }
    }

    public static int[] dims(class_2960 id) {
        return id == null ? null : DIMS.get(id);
    }

    /** 断开/切服时清掉动态纹理和内存缓存，磁盘保留给下次用。 */
    public static void cleanup() {
        generation++;
        class_310 mc = class_310.method_1551();
        class_1060 tm = mc == null ? null : mc.method_1531();
        if (tm != null) {
            for (class_2960 id : REGISTERED) {
                try { tm.method_4615(id); } catch (Throwable ignored) {}
            }
        }
        for (Pending p : QUEUE) {
            try { p.image.close(); } catch (Throwable ignored) {}
        }
        REGISTERED.clear();
        CACHE.clear();
        DIMS.clear();
        IN_FLIGHT.clear();
        FAILED.clear();
        QUEUE.clear();
    }

    public static int cachedCount() {
        return CACHE.size();
    }

    public static int pendingCount() {
        return QUEUE.size();
    }

    /** 磁盘缓存条目数，诊断用。 */
    public static int diskCount() {
        File[] fs = diskDir().listFiles((d, n) -> n.endsWith(".bin"));
        return fs == null ? 0 : fs.length;
    }

    /** 磁盘缓存目录，诊断用。 */
    public static String diskPath() {
        return diskDir().getAbsolutePath();
    }

    // ---- 磁盘缓存 ----

    private static File diskDir() {
        if (diskDir != null) return diskDir;
        File base = null;
        try {
            class_310 mc = class_310.method_1551();
            base = mc == null ? null : mc.field_1697;
        } catch (Throwable ignored) {
        }
        if (base == null) base = new File(".");
        File d = new File(base, "twinproxy/moduicache");
        try { d.mkdirs(); } catch (Throwable ignored) {}
        diskDir = d;
        return d;
    }

    /** 文件名只用安全字符，再拼 hash 排除不同 key 归一后撞名 */
    private static File fileFor(String key) {
        int h = key.hashCode() & 0x7fffffff;
        return new File(diskDir(), sanitize(key) + "_" + Integer.toHexString(h) + ".bin");
    }

    private static byte[] diskLoad(String key) {
        try {
            File f = fileFor(key);
            if (!f.isFile() || f.length() <= 0 || f.length() > MAX_BYTES) return null;
            byte[] b = Files.readAllBytes(f.toPath());
            f.setLastModified(System.currentTimeMillis());
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void diskSave(String key, byte[] bytes) {
        try {
            File f = fileFor(key);
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            Files.write(tmp.toPath(), bytes);
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable ignored) {
        }
    }

    /** 每个进程只扫一次，超上限按最后访问时间从老到新删。 */
    private static void pruneDiskOnce() {
        if (diskPruned) return;
        diskPruned = true;
        try {
            File[] all = diskDir().listFiles((d, n) -> n.endsWith(".bin"));
            if (all == null || all.length == 0) return;
            long total = 0;
            for (File f : all) total += f.length();
            if (all.length <= DISK_MAX_FILES && total <= DISK_MAX_BYTES) return;
            List<File> files = new ArrayList<>();
            java.util.Collections.addAll(files, all);
            files.sort((a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            int i = 0;
            while (i < files.size() && (files.size() - i > DISK_MAX_FILES || total > DISK_MAX_BYTES)) {
                File f = files.get(i++);
                total -= f.length();
                try { f.delete(); } catch (Throwable ignored) {}
            }
            RLog.info("[ModUI] 贴图磁盘缓存清理完成，保留 " + (files.size() - i) + " 个");
        } catch (Throwable ignored) {
        }
    }

    // ---- 网络 ----

    private static byte[] fetch(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        try {
            c.setConnectTimeout(TIMEOUT_CONNECT);
            c.setReadTimeout(TIMEOUT_READ);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "TwinProxy-ModUI/1.0");
            c.setRequestProperty("Accept", "image/png,image/jpeg,image/*");
            c.connect();
            int code = c.getResponseCode();
            if (code != 200) throw new RuntimeException("HTTP " + code);
            try (InputStream in = c.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream(8192)) {
                byte[] buf = new byte[8192];
                int r, total = 0;
                while ((r = in.read(buf)) > 0) {
                    total += r;
                    if (total > MAX_BYTES) throw new RuntimeException("图像过大");
                    out.write(buf, 0, r);
                }
                return out.toByteArray();
            }
        } finally {
            try { c.disconnect(); } catch (Throwable ignored) {}
        }
    }

    /** Identifier 只允许 [a-z0-9/._-] */
    private static String sanitize(String s) {
        String r = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
        if (r.isEmpty()) r = "t";
        if (r.length() > 64) r = r.substring(0, 64);
        return r;
    }
}
