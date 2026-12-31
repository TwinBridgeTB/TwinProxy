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
        // set_border_size: 只有一个 double。有尾随字段时取前 8 字节，别因为长了就判负
        if (typeName.indexOf("set_border_size") >= 0) {
            if (body.length < 8) {
                noteMiss(typeName, body);
                return null;
            }
            return body.length == 8 ? body : java.util.Arrays.copyOf(body, 8);
        }
        boolean ok;
        if (typeName.indexOf("set_border_lerp_size") >= 0
                || typeName.indexOf("set_border_leap_size") >= 0)
            ok = varLongTail(body, 16);            // double old | double new | VarLong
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

    /* javap 实证（1.21.8 acr.write vs 1.21.11 adc.write）：
       A: VarInt id | UUID | VarInt type | double x,y,z | int xa,ya,za | VarInt data | byte xRot,yRot,yHeadRot
       B: VarInt id | UUID | VarInt type | double x,y,z | Vec3 movement | byte xRot,yRot,yHeadRot | VarInt data
       速度宽度 12->24，且 data 与三个角度 byte 前后对调，拼字节必错。 */
    public static Object addEntity(byte[] b) {
        if (b == null || b.length < 45)
            return null;
        int[] r = readVarInt(b, 0);
        if (r[0] < 0)
            return null;
        int id = r[0], p = r[1];
        if (p + 16 > b.length)
            return null;
        long hi = readLongBE(b, p), lo = readLongBE(b, p + 8);
        p += 16;
        int[] t = readVarInt(b, p);
        if (t[0] < 0)
            return null;
        int tid = t[0];
        p = t[1];
        GeoBridge.publishSpawn(id, tid);
        /* v1.3.3.0: 官方 acr.a(wx) 是 double×3 + int×3速度 + VarInt data + byte×3角度，
           但转发到 B 端实测 len=48（正好少掉 int×3 的 12 字节）。按剩余长度自适应，
           够 40 字节当带速度解析，否则按省略速度版解析，尾部多余字节忽略。 */
        if (p + 24 > b.length) {
            noteMiss("add_entity#short p=" + p + " len=" + b.length, b);
            return null;
        }
        double x = readDoubleBE(b, p), y = readDoubleBE(b, p + 8), z = readDoubleBE(b, p + 16);
        p += 24;
        double vx = 0.0, vy = 0.0, vz = 0.0;
        if (p + 40 <= b.length) {
            vx = readIntBE(b, p) / 8000.0;
            vy = readIntBE(b, p + 4) / 8000.0;
            vz = readIntBE(b, p + 8) / 8000.0;
            p += 12;
        }
        int data = 0;
        int[] d = readVarInt(b, p);
        if (d[0] >= 0) {
            data = d[0];
            p = d[1];
        }
        int xr = 0, yr = 0, yhr = 0;
        if (p + 3 <= b.length) {
            xr = b[p] & 0xFF;
            yr = b[p + 1] & 0xFF;
            yhr = b[p + 2] & 0xFF;
        }
        net.minecraft.class_1299 et = resolveType(tid);
        if (et == null) {
            noteMiss("add_entity#type" + tid, b);
            /* 1.3.2.3: 该交渲染器的 tid 在 B 端注册表查不到时不再丢整包，
               退到承载类型先让实体进世界，外观由 Renderer 的 geo 接管。 */
            if (!GeoBridge.publishes(tid))
                return null;
            et = carrierType();
            if (et == null) {
                noteMiss("add_entity#carrier" + tid, b);
                return null;
            }
        }
        return new net.minecraft.class_2604(id, new java.util.UUID(hi, lo), x, y, z,
                xr * 360.0f / 256.0f, yr * 360.0f / 256.0f, et, data,
                new net.minecraft.class_243(vx, vy, vz), yhr * 360.0f / 256.0f);
    }

    /* A(1.21.8)：VarInt id | int xa,ya,za；B(1.21.11)：VarInt id | Vec3。 */
    public static Object motion(byte[] b) {
        if (b == null || b.length < 13)
            return null;
        int[] r = readVarInt(b, 0);
        if (r[0] < 0)
            return null;
        int p = r[1];
        if (p + 12 > b.length)
            return null;
        return new net.minecraft.class_2743(r[0], new net.minecraft.class_243(
                readIntBE(b, p) / 8000.0, readIntBE(b, p + 4) / 8000.0, readIntBE(b, p + 8) / 8000.0));
    }

    /* 1.3.2.3: A 端 tid -> A 端名字 -> B 端同名类型。
       两端 EntityType 注册顺序有 131/151 错位（B 端新增 6 个插在中途），
       直接 byId 查会把 CAT 解成 CAMEL_HUSK 之后的所有类型全shift。 */
    private static net.minecraft.class_1299<?> resolveType(int tid) {
        String nm = AEntityTypes.nameOf(tid);
        if (nm == null)
            nm = com.twinproxypatch.GeoEntityMap.typeNameForOldId(tid);
        if (nm != null) {
            try {
                Object o = net.minecraft.class_7923.field_41177.method_63535(
                        net.minecraft.class_2960.method_60654("minecraft:" + nm));
                if (o instanceof net.minecraft.class_1299)
                    return (net.minecraft.class_1299<?>) o;
            } catch (Throwable ignored) {
            }
        }
        try {
            Object o = net.minecraft.class_7923.field_41177.method_10200(tid);
            if (o instanceof net.minecraft.class_1299)
                return (net.minecraft.class_1299<?>) o;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /* A 端 tid 在 B 端无对应类型时的承载类型，配置 geo.carrier 可换 */
    private static net.minecraft.class_1299<?> carrierType() {
        try {
            String n = "armor_stand";
            com.twinproxypatch.PatchConfig c = com.twinproxypatch.PatchConfig.CURRENT;
            if (c != null && c.geo != null && c.geo.carrier != null && !c.geo.carrier.isEmpty())
                n = c.geo.carrier;
            Object o = net.minecraft.class_7923.field_41177.method_63535(
                    net.minecraft.class_2960.method_60654(n.indexOf(':') >= 0 ? n : "minecraft:" + n));
            if (o instanceof net.minecraft.class_1299)
                return (net.minecraft.class_1299<?>) o;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int[] readVarInt(byte[] b, int p) {
        int v = 0, sh = 0;
        while (p < b.length && sh < 35) {
            int x = b[p++] & 0xFF;
            v |= (x & 0x7F) << sh;
            if ((x & 0x80) == 0)
                return new int[]{v, p};
            sh += 7;
        }
        return new int[]{-1, p};
    }

    private static int readIntBE(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16)
                | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static long readLongBE(byte[] b, int p) {
        return ((long) readIntBE(b, p) << 32) | (readIntBE(b, p + 4) & 0xFFFFFFFFL);
    }

    private static double readDoubleBE(byte[] b, int p) {
        return Double.longBitsToDouble(readLongBE(b, p));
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
