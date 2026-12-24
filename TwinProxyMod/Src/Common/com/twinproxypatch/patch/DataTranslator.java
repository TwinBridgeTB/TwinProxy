package com.twinproxypatch.patch;

import com.twinproxypatch.PatchLog;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/* 解不出来的包先试一把：认得出结构就原样放行，认不出返回 null，调用方按原逻辑吞。 */
public final class DataTranslator {

    private static final int MISS_LOG = 8;

    private static final AtomicLong seen = new AtomicLong();
    private static final Map<String, AtomicInteger> miss = new ConcurrentHashMap<String, AtomicInteger>();

    private DataTranslator() {
    }

    /** 地图包：网易自研小地图格式，B 端解不了，整包换成空更新。 */
    public static byte[] rebuild(int id, String typeName, byte[] body) {
        if (typeName == null || typeName.indexOf("map_item_data") < 0)
            return null;
        if (body == null || body.length < 2)
            return null;
        long n = seen.incrementAndGet();
        if (n <= 5 || n % 500 == 0)
            PatchLog.info("xlate: map id=" + id + " len=" + body.length
                    + " head=" + hex(body, 16));
        EcMapSink.accept(id, body);
        return emptyUpdate();
    }

    /* VarInt mapId=0 | scale=0 | locked=0 | 无图标 | 无色块 */
    private static byte[] emptyUpdate() {
        return new byte[5];
    }

    /** 被规则吞的包：按原版结构认一遍，认得出原样放行，认不出记样本返回 null。 */
    public static byte[] attempt(int id, String typeName, byte[] body) {
        if (typeName == null || body == null || body.length < 2)
            return null;
        boolean ok;
        if (typeName.indexOf("set_border_lerp_size") >= 0
                || typeName.indexOf("set_border_leap_size") >= 0)
            ok = varLongTail(body, 16);            // double old | double new | VarLong
        else if (typeName.indexOf("set_border_size") >= 0)
            ok = body.length == 8;                 // double diameter
        else if (typeName.indexOf("remove_mob_effect") >= 0)
            ok = varIntPair(body);                 // VarInt entityId | VarInt effectId
        else
            return null;
        if (ok)
            return body;
        noteMiss(typeName, body);
        return null;
    }

    /* 前 off 字节后跟一个 VarLong，正好读完 */
    private static boolean varLongTail(byte[] b, int off) {
        if (b.length < off + 1)
            return false;
        int p = off, sh = 0;
        while (p < b.length && sh < 64) {
            int x = b[p++] & 0xFF;
            if ((x & 0x80) == 0)
                return p == b.length;
            sh += 7;
        }
        return false;
    }

    /* 两个 VarInt，正好读完 */
    private static boolean varIntPair(byte[] b) {
        int p = 0;
        for (int i = 0; i < 2; i++) {
            int sh = 0;
            boolean done = false;
            while (p < b.length && sh < 35) {
                int x = b[p++] & 0xFF;
                if ((x & 0x80) == 0) {
                    done = true;
                    break;
                }
                sh += 7;
            }
            if (!done)
                return false;
        }
        return p == b.length;
    }

    /* 每种类型只打前几次，够看结构就行 */
    private static void noteMiss(String typeName, byte[] body) {
        AtomicInteger c = miss.get(typeName);
        if (c == null) {
            miss.putIfAbsent(typeName, new AtomicInteger());
            c = miss.get(typeName);
        }
        if (c.incrementAndGet() <= MISS_LOG)
            PatchLog.info("xlate: 认不出 " + typeName + " len=" + body.length
                    + " head=" + hex(body, 24));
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
