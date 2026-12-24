package com.twinproxypatch.patch;

import com.twinproxypatch.PatchLog;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/* EC 私有地图包接收口：收下来、落盘、统计，并给渲染层留一个消费者钩子。 */
public final class EcMapSink {

    /* 落盘上限，-Dtwinproxy.ecmap.max 可改 */
    private static final int DUMP_MAX = Integer.getInteger("twinproxy.ecmap.max", 64);

    private static final AtomicInteger dumped = new AtomicInteger();
    private static final AtomicInteger packets = new AtomicInteger();
    private static final AtomicLong bytes = new AtomicLong();

    /* 渲染器/外部接管点：拿到完整包体 */
    private static volatile Consumer<byte[]> hook;

    private EcMapSink() {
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

    /** 收到一个 EC 私有地图包。netId 是 B 端看到的事件 id，body 是原始包体。 */
    public static void accept(int netId, byte[] body) {
        if (body == null || body.length == 0)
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
        if (dumped.get() < DUMP_MAX)
            dump(body);
    }

    public static int received() {
        return packets.get();
    }

    public static long receivedBytes() {
        return bytes.get();
    }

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
