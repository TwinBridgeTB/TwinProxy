package com.twinproxypatch.patch;

import com.twinproxypatch.PatchLog;

import java.nio.charset.StandardCharsets;

/**
 * EC ModUI 的 custom_payload 中继。
 *
 * B 端原版不认识 floodgate:netease / moduiclient:data 这些通道，直接交给解码器会崩。
 * 所以在这里先认通道名：是 ModUI 的就吃掉，把体反射丢给 Renderer 的 ModUiBridge；
 * 不是（brand / register / fabric:accepted 之类）就原样放过。
 *
 * Patch → Renderer 只走反射，不硬依赖。
 */
public final class ModUiRelay {

    private static volatile java.lang.reflect.Method INGEST;
    private static volatile boolean tried;

    private static int nHit, nPass, nErr;
    private static volatile String last = "";

    private ModUiRelay() {}

    /** 返回 true 表示这个包已经被 ModUI 接管，调用方应丢弃不再转发 */
    public static boolean feed(byte[] raw) {
        if (raw == null || raw.length < 2) return false;
        int i = 0, v = 0, s = 0;
        while (i < raw.length) {
            byte c = raw[i++];
            v |= (c & 0x7F) << s;
            s += 7;
            if ((c & 0x80) == 0) break;
            if (s > 21) return false;
        }
        if (v <= 0 || i + v > raw.length) return false;

        String ch;
        try {
            ch = new String(raw, i, v, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return false;
        }
        if (!isModUi(ch)) {
            nPass++;
            return false;
        }

        byte[] body = new byte[raw.length - i - v];
        System.arraycopy(raw, i + v, body, 0, body.length);
        last = ch + "/" + body.length;
        nHit++;
        invoke(ch, body);
        return true;
    }

    private static boolean isModUi(String ch) {
        if (ch == null) return false;
        if (ch.startsWith("floodgate:netease")) return true;
        if (ch.startsWith("moduiclient:")) return true;
        if (ch.equals("vv:mod_details")) return true;
        if (ch.startsWith("netease_bridge:")) return true;
        return false;
    }

    private static void invoke(String ch, byte[] body) {
        try {
            java.lang.reflect.Method m = INGEST;
            if (m == null && !tried) {
                tried = true;
                try {
                    Class<?> c = Class.forName("com.twinproxypatchrenderer.modui.ModUiBridge");
                    m = c.getMethod("ingest", String.class, byte[].class);
                    INGEST = m;
                } catch (Throwable t) {
                    PatchLog.info("ModUI: Renderer 未就绪，事件丢弃 " + t);
                    return;
                }
            }
            if (m == null) return;
            m.invoke(null, ch, body);
        } catch (Throwable t) {
            nErr++;
            PatchLog.warn("ModUI: 转发失败 " + ch + ": " + t);
        }
    }

    public static String stat() {
        return "hit=" + nHit + " pass=" + nPass + " err=" + nErr + " last=" + last;
    }

    public static void reset() {
        nHit = nPass = nErr = 0;
        last = "";
    }
}
