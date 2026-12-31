package com.twinproxypatchrenderer.modui;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 极简 MsgPack 解码器。
 * 只支持 EC ModUI 实际用到的类型：nil / bool / int / float / str / bin / array / map。
 * 不引入外部依赖，产物里不用带 msgpack-core。
 */
public final class MsgPackLite {

    private final byte[] b;
    private int p;

    private MsgPackLite(byte[] b) {
        this.b = b;
        this.p = 0;
    }

    /** 解出第一个完整对象 */
    public static Object unpack(byte[] data) {
        if (data == null || data.length == 0) return null;
        MsgPackLite u = new MsgPackLite(data);
        return u.value();
    }

    /** 解出全部对象（一个包体里可能并排多个） */
    public static List<Object> unpackAll(byte[] data) {
        List<Object> out = new ArrayList<>();
        if (data == null || data.length == 0) return out;
        MsgPackLite u = new MsgPackLite(data);
        while (u.p < u.b.length) out.add(u.value());
        return out;
    }

    private Object value() {
        if (p >= b.length) return null;
        int c = b[p++] & 0xFF;

        // positive fixint
        if (c <= 0x7F) return (long) c;
        // negative fixint
        if (c >= 0xE0) return (long) (byte) c;
        // fixmap
        if (c >= 0x80 && c <= 0x8F) return map(c & 0x0F);
        // fixarray
        if (c >= 0x90 && c <= 0x9F) return array(c & 0x0F);
        // fixstr
        if (c >= 0xA0 && c <= 0xBF) return str(c & 0x1F);

        switch (c) {
            case 0xC0: return null;
            case 0xC2: return Boolean.FALSE;
            case 0xC3: return Boolean.TRUE;
            case 0xC4: return bin(u8());
            case 0xC5: return bin(u16());
            case 0xC6: return bin((int) u32());
            case 0xC7: { int n = u8(); p++; return bin(n); }
            case 0xC8: { int n = u16(); p++; return bin(n); }
            case 0xC9: { int n = (int) u32(); p++; return bin(n); }
            case 0xCA: return (double) f32();
            case 0xCB: return f64();
            case 0xCC: return (long) u8();
            case 0xCD: return (long) u16();
            case 0xCE: return (long) u32();
            case 0xCF: return u64();
            case 0xD0: return (long) i8();
            case 0xD1: return (long) i16();
            case 0xD2: return (long) i32();
            case 0xD3: return i64();
            case 0xD4: { p++; return bin(1); }
            case 0xD5: { p++; return bin(2); }
            case 0xD6: { p++; return bin(4); }
            case 0xD7: { p++; return bin(8); }
            case 0xD8: { p++; return bin(16); }
            case 0xD9: return str(u8());
            case 0xDA: return str(u16());
            case 0xDB: return str((int) u32());
            case 0xDC: return array(u16());
            case 0xDD: return array((int) u32());
            case 0xDE: return map(u16());
            case 0xDF: return map((int) u32());
            default: return null;
        }
    }

    private List<Object> array(int n) {
        List<Object> a = new ArrayList<>(n);
        for (int i = 0; i < n; i++) a.add(value());
        return a;
    }

    private Map<String, Object> map(int n) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            Object k = value();
            Object v = value();
            m.put(k == null ? "null" : String.valueOf(k), v);
        }
        return m;
    }

    private String str(int n) {
        if (p + n > b.length) n = Math.max(0, b.length - p);
        String s = new String(b, p, n, StandardCharsets.UTF_8);
        p += n;
        return s;
    }

    private byte[] bin(int n) {
        if (p + n > b.length) n = Math.max(0, b.length - p);
        byte[] o = new byte[n];
        System.arraycopy(b, p, o, 0, n);
        p += n;
        return o;
    }

    private int u8() { return b[p++] & 0xFF; }

    private int i8() { return b[p++]; }

    private int u16() { int v = ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF); p += 2; return v; }

    private int i16() { int v = (short) (((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF)); p += 2; return v; }

    private long u32() {
        long v = ((long) (b[p] & 0xFF) << 24) | ((long) (b[p + 1] & 0xFF) << 16)
                | ((long) (b[p + 2] & 0xFF) << 8) | (long) (b[p + 3] & 0xFF);
        p += 4;
        return v;
    }

    private int i32() { return (int) u32(); }

    private long u64() {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (b[p + i] & 0xFF);
        p += 8;
        return v;
    }

    private long i64() { return u64(); }

    private float f32() {
        int bits = (int) u32();
        return Float.intBitsToFloat(bits);
    }

    private double f64() {
        long bits = u64();
        return Double.longBitsToDouble(bits);
    }
}
