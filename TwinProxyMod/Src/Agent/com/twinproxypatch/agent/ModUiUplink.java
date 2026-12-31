package com.twinproxypatch.agent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * EC ModUI 上行发包（A 端到此为止的唯一出口）。
 *
 * 链路：B 端点按钮 -> 发 twinproxy:modui -> D 侧在 A 的 JVM 里认出这个包 ->
 * 调这里的 send() -> 由 A 自己的 connection 发 moduiclient:data 给真服务器。
 *
 * 为什么要额外改 class_8711 的 write：那个 record 只有 Identifier，压根不存字节，
 * 官方写出去就是空 payload。所以字节走这里的队列，注入后的 write 按通道名取一份补上。
 * 跟 B 端 UnknownPayloadWriteMixin 是同一套思路，只是 A 端没有 mixin，靠 Agent 改字节码。
 */
public final class ModUiUplink {

    /** 官方 ModUIClient 的 C2S 通道名（MOD_ID="moduiclient" + "data"） */
    public static final String CHANNEL = "moduiclient:data";

    /** 同一通道最多攒几个包，超了清空重来，避免长时间发不出去把内存吃掉 */
    private static final int MAX_QUEUE = 8;

    private static final Map<String, ConcurrentLinkedQueue<byte[]>> QUEUE = new ConcurrentHashMap<>();

    /**
     * D（DLL）有没有把上行接走。接了的话，这个包由 D 直接原样甩给 S，
     * Agent 这边只负责把它吞掉、别再发一次，不然 S 会收到两份。
     * 由 native 在挂载成功时调 setNativeForward(true) 置位。
     */
    private static volatile boolean nativeForward;
    private static volatile int nSwallowed;

    public static void setNativeForward(boolean on) {
        nativeForward = on;
    }

    public static boolean isNativeForward() {
        return nativeForward;
    }

    /** jar 侧只吞不发时记一笔，诊断用 */
    public static void noteSwallowed() {
        nSwallowed++;
    }

    private static volatile int nSent, nPoll, nFail;
    private static volatile String lastErr = "";

    private ModUiUplink() {}

    /**
     * 把一段 msgpack 发到真服务器。data 应该已经是「int type(=1) + msgpack」的完整体，
     * 也就是和 B 端 ModUiClick 拼出来的 body 完全一致，不需要再包一层。
     */
    public static boolean send(byte[] data) {
        if (data == null || data.length == 0) {
            nFail++;
            lastErr = "empty";
            return false;
        }
        try {
            net.minecraft.class_310 mc = net.minecraft.class_310.method_1551();
            if (mc == null) {
                nFail++;
                lastErr = "no client";
                return false;
            }
            net.minecraft.class_634 nh = mc.method_1562();
            if (nh == null) {
                nFail++;
                lastErr = "no handler";
                return false;
            }
            net.minecraft.class_2535 conn = nh.method_48296();
            if (conn == null) {
                nFail++;
                lastErr = "no conn";
                return false;
            }
            offer(CHANNEL, data);
            net.minecraft.class_2960 id = net.minecraft.class_2960.method_60654(CHANNEL);
            conn.method_10743(new net.minecraft.class_2817(new net.minecraft.class_8711(id)));
            nSent++;
            return true;
        } catch (Throwable t) {
            nFail++;
            lastErr = t.getClass().getSimpleName() + ": " + t.getMessage();
            return false;
        }
    }

    /** 把字节挂到某个通道的队列上，等 write 注入来取 */
    public static void offer(String channel, byte[] data) {
        if (channel == null || data == null) return;
        ConcurrentLinkedQueue<byte[]> q = QUEUE.computeIfAbsent(channel, k -> new ConcurrentLinkedQueue<>());
        while (q.size() >= MAX_QUEUE) q.poll();
        q.add(data);
    }

    /**
     * 给注入后的 write 用：按通道名取一份，没有就返回空数组。
     * 刻意不返回 null —— 注入代码要保持无分支，空数组写进去是 0 字节，等于没写。
     */
    public static byte[] pollOrEmpty(String channel) {
        if (channel == null) return EMPTY;
        ConcurrentLinkedQueue<byte[]> q = QUEUE.get(channel);
        if (q == null) return EMPTY;
        byte[] d = q.poll();
        if (d == null) return EMPTY;
        nPoll++;
        return d;
    }

    private static final byte[] EMPTY = new byte[0];

    /** 队列里还剩多少（诊断用） */
    public static int backlog(String channel) {
        ConcurrentLinkedQueue<byte[]> q = channel == null ? null : QUEUE.get(channel);
        return q == null ? 0 : q.size();
    }

    public static String stat() {
        return "sent=" + nSent + " poll=" + nPoll + " fail=" + nFail + " backlog=" + backlog(CHANNEL)
                + " nativeForward=" + nativeForward + " swallowed=" + nSwallowed
                + (lastErr.isEmpty() ? "" : " lastErr=" + lastErr);
    }
}
