package com.twinproxypatch;

/* B 端退出定位,记录"最后一个 clientbound 包"和"最近一次解码失败"， */
public final class ExitPacketTracker {

    /** 环形缓冲：记录最近成功解码的包（断线时输出前 DUMP_COUNT 个） */
    private static final int RING_SIZE = 8;
    private static final int DUMP_COUNT = 5;
    private static final int[] ringIds = new int[RING_SIZE];
    private static final String[] ringTypes = new String[RING_SIZE];
    private static volatile int ringWrite = 0;   // 下一个写入位（0..RING_SIZE-1）
    private static volatile int ringCount = 0;   // 已写入总数（<RING_SIZE 表示还没满）

    /** 最近一次解码失败（被容错吞掉的除外）的包 ID（-1 = 无） */
    private static volatile int lastFailId = -1;
    private static volatile String lastFailType = "";
    private static volatile String lastFailError = "";
    private static volatile long lastFailMillis = 0L;

    private ExitPacketTracker() {
    }

    /** 解码成功：写入环形缓冲。低频且无锁竞争（synchronized 极短临界区，每包可调用）。 */
    public static synchronized void onDecoded(int id, String type) {
        ringIds[ringWrite] = id;
        ringTypes[ringWrite] = type == null ? "" : type;
        ringWrite = (ringWrite + 1) % RING_SIZE;
        if (ringCount < RING_SIZE) {
            ringCount++;
        }
    }

    /** 解码失败（即将重抛/断线，不是容错吞包）：立即记日志 + 保存现场。 */
    public static void onDecodeFailed(int id, String type, Throwable t) {
        lastFailId = id;
        lastFailType = type == null ? "" : type;
        lastFailError = describe(t);
        lastFailMillis = System.currentTimeMillis();
        PatchLog.error("【断线定位】解码失败包 id=" + id
                + " type=" + (lastFailType.isEmpty() ? "?" : lastFailType)
                + " error=" + lastFailError);
    }

    /** 断线时输出定位信息（PatchCore.onDisconnected 调用）：最近收到的前 5 个包 + 解码失败包。 */
    public static void dumpToLog() {
        synchronized (ExitPacketTracker.class) {
            int n = Math.min(ringCount, DUMP_COUNT);
            if (n > 0) {
                PatchLog.warn("【断线定位】退出前最近收到的 " + n + " 个包:");
                for (int i = 0; i < n; i++) {
                    int idx = (ringWrite - n + i + RING_SIZE) % RING_SIZE;
                    String t = ringTypes[idx];
                    PatchLog.warn("  #" + (i + 1) + " id=" + ringIds[idx]
                            + " type=" + (t.isEmpty() ? "?" : t));
                }
            } else {
                PatchLog.warn("【断线定位】退出前未收到任何包");
            }
        }
        if (lastFailId >= 0) {
            long ageSec = (System.currentTimeMillis() - lastFailMillis) / 1000L;
            PatchLog.warn("【断线定位】最近解码失败包: id=" + lastFailId
                    + " type=" + (lastFailType.isEmpty() ? "?" : lastFailType)
                    + " error=" + lastFailError + "（约 " + ageSec + " 秒前）");
        }
    }

    private static String describe(Throwable t) {
        if (t == null) {
            return "null";
        }
        String m = t.getMessage();
        return t.getClass().getName() + (m != null && !m.isEmpty() ? ": " + m : "");
    }
}
