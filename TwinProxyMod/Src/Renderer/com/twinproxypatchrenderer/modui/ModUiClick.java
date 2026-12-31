package com.twinproxypatchrenderer.modui;

import com.twinproxypatchrenderer.RLog;
import net.minecraft.class_2540;
import net.minecraft.class_2817;
import net.minecraft.class_2960;
import net.minecraft.class_310;
import net.minecraft.class_634;
import net.minecraft.class_8711;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * ModUI 点击回包。
 * <p>
 * 报文格式照抄官方 PyRpcCodec.buildButtonClickC2S：
 * ["ModEventC2S", ["ECNukkitClientMod", "ECNukkitClientSystem", eventName, eventData], nil]
 * eventData = {TouchEvent:int, ButtonPath:str, buttonName:str, playerId:str}
 * <p>
 * 外面还套一层 int type（1 = PY_RPC_DATA），和 S2C 同理。
 */
public final class ModUiClick {

    private static final String MOD_NAME = "ECNukkitClientMod";
    private static final String CLIENT_SYSTEM = "ECNukkitClientSystem";
    private static final int TYPE_PY_RPC = 1;

    /** 官方 mod 用的通道 */
    private static final String CH_MODUI = "moduiclient:data";
    /** EC 在 A 端用的通道 */
    private static final String CH_EC = "floodgate:netease";

    private static int nClick, nSent, nFail;
    private static String lastErr = "";

    private ModUiClick() {}

    public static void onButton(String uiName, String buttonPath, String buttonName, boolean stack) {
        nClick++;
        String ev = stack ? "RequestClickStackBtEvent" : "RequestClickHudBtEvent";
        byte[] mp = build(ev, buttonPath, buttonName);
        if (mp == null) {
            nFail++;
            lastErr = "build failed";
            return;
        }
        // 外层：int type(1=PY_RPC) + msgpack，和 S2C 同构
        byte[] body = new byte[4 + mp.length];
        body[0] = 0;
        body[1] = 0;
        body[2] = 0;
        body[3] = (byte) TYPE_PY_RPC;
        System.arraycopy(mp, 0, body, 4, mp.length);

        lastPath = buttonPath;
        lastBytes = body;
        RLog.info("ModUI 点击 " + ev + " path=" + buttonPath + " name=" + buttonName
                + " bytes=" + body.length);
        if (sendNow(CH_MODUI, body)) return;
        if (sendNow(CH_EC, body)) return;
        nFail++;
    }

    // ---------- 真正发包：走未注册通道，字节由 Mixin 在编码时补进去 ----------

    private static final java.util.Map<String, java.util.ArrayDeque<byte[]>> PENDING =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 往队列里塞一份数据，然后发一个 class_8711（未注册通道）包。
     * 编码时 UnknownPayloadWriteMixin 会按通道名把字节写出来。
     */
    private static boolean sendNow(String channel, byte[] data) {
        try {
            class_310 mc = class_310.method_1551();
            if (mc == null) {
                lastErr = "no client";
                return false;
            }
            class_634 nh = mc.method_1562();
            if (nh == null) {
                lastErr = "no handler";
                return false;
            }
            net.minecraft.class_2535 conn = nh.method_48296();
            if (conn == null) {
                lastErr = "no conn";
                return false;
            }
            java.util.ArrayDeque<byte[]> q =
                    PENDING.computeIfAbsent(channel, k -> new java.util.ArrayDeque<>());
            if (q.size() > 8) q.clear();
            q.addLast(data);

            class_2960 id = class_2960.method_60654(channel);
            class_2817 pkt = new class_2817(new class_8711(id));
            conn.method_10743(pkt);
            nSent++;
            RLog.info("ModUI 已发 " + channel + " bytes=" + data.length);
            return true;
        } catch (Throwable t) {
            lastErr = String.valueOf(t);
            RLog.info("ModUI 发送失败 " + channel + ": " + t);
            return false;
        }
    }

    /** 由 Mixin 调用：编码该通道时把排队的字节写出来 */
    public static void fill(class_2960 id, class_2540 buf) {
        try {
            java.util.ArrayDeque<byte[]> q = PENDING.get(id.toString());
            if (q == null) return;
            byte[] d;
            synchronized (q) {
                d = q.pollFirst();
            }
            if (d == null) return;
            buf.method_10813(d);
            RLog.info("ModUI 编码带出 " + id + " bytes=" + d.length);
        } catch (Throwable t) {
            RLog.info("ModUI 编码补字节失败 " + t);
        }
    }

    private static String lastPath = "";
    private static byte[] lastBytes;

    /** 给 Patch/DLL 取走最近一次点击报文，用于真正发出去 */
    public static byte[] takeLast() {
        byte[] b = lastBytes;
        lastBytes = null;
        return b;
    }

    public static String lastPath() {
        return lastPath;
    }

    // ---------- MsgPack 打包（只支持用到的那几种类型）----------

    static byte[] build(String eventName, String buttonPath, String buttonName) {
        try {
            Out o = new Out();
            o.arrayHeader(3);
            o.str("ModEventC2S");
            o.arrayHeader(4);
            o.str(MOD_NAME);
            o.str(CLIENT_SYSTEM);
            o.str(eventName);
            o.mapHeader(4);
            o.str("TouchEvent");
            o.integer(0);
            o.str("ButtonPath");
            o.str(buttonPath);
            o.str("buttonName");
            o.str(buttonName);
            o.str("playerId");
            o.str("");
            o.nil();
            return o.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 极简 MsgPack 写入器 */
    static final class Out extends ByteArrayOutputStream {
        void arrayHeader(int n) {
            if (n < 16) write(0x90 | n);
            else {
                write(0xDC);
                write((n >> 8) & 0xFF);
                write(n & 0xFF);
            }
        }

        void mapHeader(int n) {
            if (n < 16) write(0x80 | n);
            else {
                write(0xDE);
                write((n >> 8) & 0xFF);
                write(n & 0xFF);
            }
        }

        void str(String s) {
            if (s == null) s = "";
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            int n = b.length;
            if (n < 32) write(0xA0 | n);
            else if (n < 256) {
                write(0xD9);
                write(n);
            } else {
                write(0xDA);
                write((n >> 8) & 0xFF);
                write(n & 0xFF);
            }
            write(b, 0, n);
        }

        void integer(int v) {
            if (v >= 0 && v < 128) write(v);
            else if (v >= -32 && v < 0) write(v & 0xFF);
            else {
                write(0xD2);
                write((v >>> 24) & 0xFF);
                write((v >>> 16) & 0xFF);
                write((v >>> 8) & 0xFF);
                write(v & 0xFF);
            }
        }

        void nil() {
            write(0xC0);
        }
    }

    public static String stat() {
        return "click=" + nClick + " sent=" + nSent + " fail=" + nFail
                + (lastErr.isEmpty() ? "" : " err=" + lastErr);
    }
}
