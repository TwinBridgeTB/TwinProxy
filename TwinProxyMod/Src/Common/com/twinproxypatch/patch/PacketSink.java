package com.twinproxypatch.patch;

import com.twinproxypatch.PatchLog;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/* 所有被丢弃/吞掉的包统一落盘出口。每种(原因+类型+长度)留一份样本，计数一直累加。 */
public final class PacketSink {

    /* 落盘样本上限，-Dtwinproxy.dropdump.max 可改 */
    private static final int MAX = Integer.getInteger("twinproxy.dropdump.max", 600);

    private static final AtomicInteger dumped = new AtomicInteger();
    private static final AtomicLong packets = new AtomicLong();
    private static final AtomicLong bytes = new AtomicLong();
    private static final Map<String, long[]> STAT = new ConcurrentHashMap<>();
    private static final java.util.Set<String> SEEN = ConcurrentHashMap.newKeySet();

    private PacketSink() {
    }

    public static String dir() {
        String env = System.getProperty("twinproxy.dropdump");
        if (env != null && !env.isEmpty())
            return env;
        String base = PatchLog.logDir();
        if (base == null || base.isEmpty())
            base = "logs";
        /* A、B 是两个 JVM，日志目录可能撞在一起，按 pid 分子目录避免样本互相覆盖 */
        long pid = 0L;
        try {
            pid = ProcessHandle.current().pid();
        } catch (Throwable ignored) {
        }
        return base + "\\twinproxy_diag\\dropped\\p" + pid;
    }

    /* 只计数不落盘：大包已由别的通道留样时用 */
    public static void count(String reason, String type, int len) {
        tally(reason, type, len);
    }

    public static void dump(String reason, int id, String type, byte[] body) {
        if (body == null || body.length == 0)
            return;
        String key = reason + "|" + type + "|" + body.length;
        tally(reason, type, body.length);
        if (!SEEN.add(key) || dumped.get() >= MAX)
            return;
        dumped.incrementAndGet();
        try {
            File d = new File(dir());
            if (!d.isDirectory())
                d.mkdirs();
            String name = reason + "_" + safe(type) + "_" + body.length;
            File f = new File(d, String.format("%04d_%s.bin", dumped.get(), name));
            FileOutputStream os = new FileOutputStream(f);
            try {
                os.write(body);
            } finally {
                os.close();
            }
            writeMeta(new File(d, String.format("%04d_%s.txt", dumped.get(), name)),
                    reason, id, type, body);
            PatchLog.warn("dropdump: 留样 " + f.getName() + " id=" + id + " reason=" + reason);
        } catch (Throwable t) {
            PatchLog.warn("dropdump: 落盘失败 " + t);
        }
    }

    /* ================= 全量包序列（v1.3.2.0） =================
       每个进入解码器的包记一行：wire id（A 端口径）、net id（映射后 B 端口径）、
       包名、长度、头 32 字节。用来找出 EC 占用了哪些 id、塞了什么私有包体。 */
    private static final int SEQ_MAX = Integer.getInteger("twinproxy.seq.max", 4000);

    private static final AtomicInteger SEQ_N = new AtomicInteger();
    private static final Object SEQ_LOCK = new Object();
    private static java.io.BufferedWriter SEQ_W;

    public static void dumpSeq(int wireId, int netId, String type, int len, byte[] head) {
        if (SEQ_N.get() >= SEQ_MAX)
            return;
        synchronized (SEQ_LOCK) {
            try {
                if (SEQ_W == null) {
                    String base = PatchLog.logDir();
                    if (base == null || base.isEmpty())
                        base = "logs";
                    File d = new File(base + "\\twinproxy_diag\\seq");
                    if (!d.isDirectory())
                        d.mkdirs();
                    long pid = 0L;
                    try {
                        pid = ProcessHandle.current().pid();
                    } catch (Throwable ignored) {
                    }
                    File f = new File(d, "seq_p" + pid + ".txt");
                    SEQ_W = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                            new FileOutputStream(f, true), StandardCharsets.UTF_8));
                    SEQ_W.write("# n | wire | net | type | len | head32");
                    SEQ_W.newLine();
                }
                int n = SEQ_N.incrementAndGet();
                if (n > SEQ_MAX)
                    return;
                SEQ_W.write(n + " | " + wireId + " | " + netId + " | " + type + " | " + len + " | " + hex(head, 32));
                SEQ_W.newLine();
                if ((n & 15) == 0)
                    SEQ_W.flush();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void flushSeq() {
        synchronized (SEQ_LOCK) {
            try {
                if (SEQ_W != null) {
                    SEQ_W.flush();
                    SEQ_W.close();
                    SEQ_W = null;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /* 退出时打一份汇总，哪类包被丢了多少一目了然 */
    public static void report() {
        flushSeq();
        if (STAT.isEmpty())
            return;
        StringBuilder sb = new StringBuilder("dropdump: 汇总 包数=" + packets.get()
                + " 字节=" + bytes.get() + " 样本=" + dumped.get());
        for (Map.Entry<String, long[]> e : STAT.entrySet()) {
            long[] v = e.getValue();
            sb.append("\n  ").append(e.getKey()).append("  x").append(v[0]).append("  ").append(v[1]).append("B");
        }
        PatchLog.info(sb.toString());
    }

    private static final java.util.concurrent.atomic.AtomicBoolean HOOK =
            new java.util.concurrent.atomic.AtomicBoolean();

    /* 第一次记数就挂退出钩子，退出时把汇总写进日志 */
    private static void hookOnce() {
        if (!HOOK.compareAndSet(false, true))
            return;
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(PacketSink::report, "twinproxy-drop-report"));
        } catch (Throwable ignored) {
        }
    }

    private static void tally(String reason, String type, int len) {
        hookOnce();
        packets.incrementAndGet();
        bytes.addAndGet(len);
        String key = reason + " " + type;
        STAT.computeIfAbsent(key, k -> new long[2]);
        long[] v = STAT.get(key);
        synchronized (v) {
            v[0]++;
            v[1] += len;
        }
    }

    private static void writeMeta(File f, String reason, int id, String type, byte[] body) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("time=").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS").format(new Date())).append('\n');
            sb.append("reason=").append(reason).append('\n');
            sb.append("id=").append(id).append('\n');
            sb.append("type=").append(type).append('\n');
            sb.append("len=").append(body.length).append('\n');
            sb.append("head=").append(hex(body, 64)).append('\n');
            FileOutputStream os = new FileOutputStream(f);
            try {
                os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            } finally {
                os.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String safe(String s) {
        if (s == null)
            return "null";
        String r = s.replaceAll("[^A-Za-z0-9._-]", "_");
        return r.length() > 60 ? r.substring(r.length() - 60) : r;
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
