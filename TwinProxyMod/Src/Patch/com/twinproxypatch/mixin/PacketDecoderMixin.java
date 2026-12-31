package com.twinproxypatch.mixin;

import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.DecoderException;
import net.minecraft.class_8703;
import net.minecraft.class_9136;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/* 拦截原版 PacketDecoder（class_9136，method_56425 = decode）： */
@Mixin(net.minecraft.class_9136.class)
public abstract class PacketDecoderMixin {

    /** 包 ID → Entry 列表（原版 PacketDecoder 的表） */
    @Shadow
    @Final
    private java.util.List field_48578;

    /* v1.3.1.11: EC 把 JoinGame 包体塞在 play 表别的 id 上（实测落在 move_minecart 槽位）。
       原版解完会查剩余字节，我们的 Overwrite 丢了这个检查，垃圾对象直接进 handler → 协议错误。
       这里运行期在 B 端表里扫出 login 的 id，剩余分支按它重解。 */
    private static volatile int B_LOGIN_ID = -2;
    private static volatile int B_LOGIN_REF = 0;

    /* 表一变就重扫；只有 100 项以上的表才整体打日志，避免 configuration 小表刷屏 */
    private static void scanLoginTable(java.util.List<?> table) {
        if (table == null)
            return;
        int ref = System.identityHashCode(table);
        if (ref == B_LOGIN_REF)
            return;
        B_LOGIN_REF = ref;
        int found = -2;
        int n = table.size();
        for (int i = 0; i < n; i++) {
            Object t = null;
            try {
                t = accessor(table.get(i), "comp_2229");
            } catch (Throwable ignored) {
            }
            if (t == null)
                continue;
            String s = String.valueOf(t);
            if (s.endsWith(":login"))
                found = i;
        }
        B_LOGIN_ID = found;
        try {
            com.twinproxypatch.PatchLog.info("b-table: size=" + n + " loginId=" + found);
            if (n >= 100) {
                StringBuilder sb = new StringBuilder("b-table dump:");
                for (int i = 0; i < n; i++) {
                    Object t = null;
                    try {
                        t = accessor(table.get(i), "comp_2229");
                    } catch (Throwable ignored) {
                    }
                    sb.append(' ').append(i).append('=').append(t);
                }
                com.twinproxypatch.PatchLog.info(sb.toString());
            }
        } catch (Throwable ignored) {
        }
    }

    private static final java.util.concurrent.atomic.AtomicLong MISMATCH_N =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SHORT_N =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong MALFORMED_N =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong OOB_N =
            new java.util.concurrent.atomic.AtomicLong();

    /* 用 B 端 login codec 解一份包体；要求正好读完，剩一个字节都不算解通 */
    private static final java.util.concurrent.atomic.AtomicLong LOGINFIX_N =
            new java.util.concurrent.atomic.AtomicLong();

    private Object loginFix(int id, byte[] body) {
        if (B_LOGIN_ID < 0 || B_LOGIN_ID >= field_48578.size() || id == B_LOGIN_ID || body == null)
            return null;
        // JoinGame 包体就一两百字节，2B/58B 那种高频小包没必要每次都拿 login codec 试一遍
        if (body.length < 40 || body.length > 4096)
            return null;
        try {
            Object le = field_48578.get(B_LOGIN_ID);
            Object lc = accessor(le, "comp_2228");
            if (lc == null)
                return null;
            ByteBuf b = io.netty.buffer.Unpooled.wrappedBuffer(body);
            Object p = ((net.minecraft.class_9139) lc).decode(b);
            int rest = b.readableBytes();
            if (p != null && rest == 0) {
                com.twinproxypatch.PatchLog.info("login-fix: id=" + id + " -> login(" + B_LOGIN_ID
                        + ") 解通 len=" + body.length);
                com.twinproxypatch.ExitPacketTracker.onDecoded(B_LOGIN_ID, "clientbound/minecraft:login");
                return p;
            }
            long n = LOGINFIX_N.incrementAndGet();
            if (n <= 10 || n % 5000 == 0)
                com.twinproxypatch.PatchLog.warn("login-fix: 解不通 n=" + n + " id=" + id + " len=" + body.length
                        + " 剩 " + rest + "B");
        } catch (Throwable t) {
            long n = LOGINFIX_N.incrementAndGet();
            if (n <= 10 || n % 5000 == 0)
                com.twinproxypatch.PatchLog.warn("login-fix: 失败 n=" + n + " id=" + id + " " + t);
        }
        return null;
    }

    /* 需要吞掉的包类型名（Via 层误读/转换错误，无法靠"剩余字节容忍"兜底）： */
    private static final String[] DROP_TYPES = new String[]{
        "clientbound/minecraft:set_border_size",
        "clientbound/minecraft:set_border_leap_size",
        "clientbound/minecraft:set_border_lerp_size",
        "clientbound/minecraft:remove_mob_effect",
        // v1.2.9.9: 网易地图包体是自研小地图数据。vanilla 解码器有时能"读过去"，
        // 解出来的对象内容却是错的（图标表/色块对不上），到 handle 直接 Network
        // Protocol Error，连异常栈都不留。所有地图包在解码前整包丢弃。
        "clientbound/minecraft:map_item_data"
    };

    private static boolean isDropType(int id, Object type) {
        if (type == null)
            return false;
        String s = String.valueOf(type);
        // v1.1.1.6: 规则引擎优先,policy.rules + netease.blockMagicPackets + blockPacketIds
        // 全部生效，控制面板 DROP 开关（改 rules）真实驱动吞包；引擎异常时回退硬编码名单
        try {
            int act = com.twinproxypatch.hotreload.StrategyGateway.active()
                    .filterPacket(id, s, currentVersion());
            if (act == com.twinproxypatch.hotreload.PatchStrategy.DROP)
                return true;
            if (act == com.twinproxypatch.hotreload.PatchStrategy.PASS)
                return false;
        } catch (Throwable ignored) {
            // 引擎不可用（类加载异常等）→ 走下方硬编码名单
        }
        for (String t : DROP_TYPES) {
            if (t.equals(s))
                return true;
        }
        return false;
    }

    /** 包体快照，不动 readerIndex */
    private static byte[] snapshot(ByteBuf buf) {
        int n = buf.readableBytes();
        byte[] b = new byte[n];
        buf.getBytes(buf.readerIndex(), b);
        return b;
    }

    /* 诊断（临时）：注册表/标签包落盘一份原始包体字节。 */
    private static final java.util.Set<String> DIAG_DUMPED =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    private static void diagDump(int netId, String typeName, Object packet, byte[] snap) {
        try {
            String key = "";
            try {
                Object k = accessor(packet, "comp_2258");
                if (k != null) key = String.valueOf(k);
            } catch (Throwable ignored) {
            }
            if (key.isEmpty()) key = String.valueOf(typeName);
            String safe = key.replaceAll("[^A-Za-z0-9._-]", "_");
            if (safe.length() > 90) safe = safe.substring(safe.length() - 90);
            String name = (typeName != null && typeName.indexOf("update_tags") >= 0 ? "tags_" : "reg_") + safe;
            if (!DIAG_DUMPED.add(name))
                return;
            java.io.File dir = new java.io.File(com.twinproxypatch.PatchLog.logDir() + "\\twinproxy_diag");
            dir.mkdirs();
            java.io.File f = new java.io.File(dir, "pkt_" + name + ".bin");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
            try {
                fos.write(snap, 0, snap.length);
            } finally {
                fos.close();
            }
            com.twinproxypatch.PatchLog.info("[diag] dump " + typeName + " id=" + netId
                    + " key=" + key + " -> " + f.getAbsolutePath() + " (" + snap.length + " B)");
        } catch (Throwable t) {
            com.twinproxypatch.PatchLog.warn("[diag] dump failed: " + t);
        }
    }

    /* v1.3.1.10 诊断：A 端 wire id 全量表。
       每个 wire id 记首样本/次样本 + 累计数，命中私有特征自动打标。
       目的：EC 不新增包号、只在既有编号上换包体，必须按包体特征把它们揪出来。 */
    private static final java.util.concurrent.atomic.AtomicInteger DIAG_SEQ =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final Object W_LOCK = new Object();
    private static final int WMAX = 512;
    private static final int[] W_CNT = new int[WMAX];
    private static final int[] W_NET = new int[WMAX];
    private static final String[] W_TYPE = new String[WMAX];
    private static final String[] W_S1 = new String[WMAX];
    private static java.io.File W_FILE = null;

    private static String privateMark(String head) {
        String h = head.replace(" ", "").toLowerCase();
        if (h.contains("766961626564726f636b"))
            return "  <== PRIVATE:viabedrock";
        if (h.contains("76625f"))
            return "  <== PRIVATE:vb_";
        if (h.contains("feffffff0f"))
            return "  <== SENTINEL:varint-2";
        if (h.contains("6d696e656372616674"))
            return "  <== ASCII:minecraft";
        return "";
    }

    private static void wireWrite(String s) {
        try {
            if (W_FILE == null) {
                java.io.File d = new java.io.File(
                        com.twinproxypatch.PatchLog.logDir() + "\\twinproxy_diag\\seq");
                d.mkdirs();
                String tag;
                try {
                    tag = String.valueOf(ProcessHandle.current().pid());
                } catch (Throwable t) {
                    tag = String.valueOf(System.currentTimeMillis());
                }
                W_FILE = new java.io.File(d, "wire_" + tag + ".txt");
                java.io.FileOutputStream f0 = new java.io.FileOutputStream(W_FILE, true);
                try {
                    f0.write(("== A 端 wire id 表  " + new java.util.Date() + " ==\n").getBytes("UTF-8"));
                } finally {
                    f0.close();
                }
            }
            java.io.FileOutputStream f = new java.io.FileOutputStream(W_FILE, true);
            try {
                f.write((s + "\n").getBytes("UTF-8"));
            } finally {
                f.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void wireTable(int wireId, int netId, Object type, ByteBuf buf) {
        if (wireId < 0 || wireId >= WMAX)
            return;
        /* v1.3.6.2: 先数次数再决定要不要拼字符串。原来每个下行包都无条件跑
           headHex(32) + toLowerCase + 四次 contains，进世界后每秒上千包全在烧 CPU 造垃圾，
           而这两行结果只有第 1、2 次和每 500 次才会被写出去。 */
        int c;
        synchronized (W_LOCK) {
            c = ++W_CNT[wireId];
        }
        if (c > 2 && c % 500 != 0)
            return;
        String tn = type == null ? "?" : String.valueOf(type);
        String head = headHex(buf, 32);
        String sample = "len=" + buf.readableBytes() + " head=" + head;
        if (c == 1) {
            synchronized (W_LOCK) {
                W_NET[wireId] = netId;
                W_TYPE[wireId] = tn;
                W_S1[wireId] = sample;
            }
            wireWrite("NEW  wire=" + wireId + " net=" + netId + " " + tn + " " + sample + privateMark(head));
        } else if (c == 2) {
            wireWrite("ALT  wire=" + wireId + " net=" + netId + " " + tn + " " + sample + privateMark(head)
                    + (sample.equals(W_S1[wireId]) ? "  [与首样本相同]" : "  [与首样本不同]"));
        } else {
            wireWrite("CNT  wire=" + wireId + " net=" + netId + " " + tn + " 累计=" + c);
        }
    }

    private static void diagSeq(int wireId, int netId, Object type, ByteBuf buf) {
        wireTable(wireId, netId, type, buf);
        int n = DIAG_SEQ.incrementAndGet();
        if (n > 300)
            return;
        try {
            com.twinproxypatch.PatchLog.info("[seq] #" + n + " wire=" + wireId + " net=" + netId
                    + " type=" + type + " len=" + buf.readableBytes() + " head=" + headHex(buf, 16));
        } catch (Throwable ignored) {
        }
    }

    /* 实体 spawn 包里的类型内码统计：服务端到底发什么类型，靠这个定位 */
    private static final java.util.concurrent.ConcurrentHashMap<Integer, Integer> AE_IDS =
            new java.util.concurrent.ConcurrentHashMap<Integer, Integer>();
    private static final java.util.concurrent.atomic.AtomicInteger AE_N =
            new java.util.concurrent.atomic.AtomicInteger();

    private static int[] readVarInt(byte[] b, int p) {
        int v = 0, sh = 0;
        while (p < b.length && sh < 35) {
            int x = b[p++] & 0xFF;
            v |= (x & 0x7F) << sh;
            if ((x & 0x80) == 0) return new int[]{v, p};
            sh += 7;
        }
        return new int[]{-1, p};
    }

    private static void diagAddEntity(String tn, ByteBuf buf) {
        if (tn == null || tn.indexOf("add_entity") < 0) return;
        try {
            int len = buf.readableBytes();
            if (len < 20 || len > (64 << 10)) return;
            byte[] b = new byte[len];
            buf.getBytes(buf.readerIndex(), b);
            int[] e = readVarInt(b, 0);
            if (e[0] < 0 || e[1] + 16 > b.length) return;
            int[] t = readVarInt(b, e[1] + 16);
            if (t[0] < 0) return;
            /* 这条必然执行（不管后面走不走按值重造），顺手把 spawn 通知给 Renderer，
               否则它实体表永远是空的 */
            com.twinproxypatch.patch.GeoBridge.publishSpawn(e[0], t[0]);
            Integer old = AE_IDS.get(t[0]);
            AE_IDS.put(t[0], old == null ? 1 : old + 1);
            int n = AE_N.incrementAndGet();
            if (n <= 60) {
                // v1.3.3.0: 连 hex 一起打，网易 1.21.8 的 add_entity 实测 len=48，
                // 与标准 59 差 11 字节，必须看真字节定字段宽度
                com.twinproxypatch.PatchLog.info("addent: 类型=" + t[0] + " 第" + n + "个 len=" + len
                        + " hex=" + headHex(buf, 64));
            }
            if (n % 200 == 0) {
                com.twinproxypatch.PatchLog.info("addent: 累计 " + n + " 个，类型分布 " + AE_IDS);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 取包体前 max 个字节的十六进制（不改 readerIndex） */
    private static String headHex(ByteBuf buf, int max) {
        try {
            int len = buf.readableBytes();
            int n = Math.min(len, max);
            int ri = buf.readerIndex();
            StringBuilder sb = new StringBuilder(n * 3);
            for (int i = 0; i < n; i++) {
                int b = buf.getUnsignedByte(ri + i);
                if (i > 0) sb.append(' ');
                if (b < 16) sb.append('0');
                sb.append(Integer.toHexString(b));
            }
            if (len > n) sb.append(" ..(").append(len).append("B)");
            return sb.toString();
        } catch (Throwable ignored) {
            return "?";
        }
    }

    /* v1.1.1.6: 当前 MC 版本，反射取 FabricLoader。 */
    private static String currentVersion() {
        try {
            Object loader = Class.forName("net.fabricmc.loader.api.FabricLoader")
                    .getMethod("getInstance").invoke(null);
            if (loader != null) {
                Object gv = loader.getClass().getMethod("getGameVersion").invoke(loader);
                if (gv != null)
                    return String.valueOf(gv);
            }
        } catch (Throwable ignored) {
            // 非 Fabric 环境 → 空版本（不做版本过滤）
        }
        try {
            com.twinproxypatch.PatchConfig c = com.twinproxypatch.PatchConfig.CURRENT;
            if (c != null && c.policy != null && c.policy.targetVersion != null
                    && !c.policy.targetVersion.trim().isEmpty()) {
                return c.policy.targetVersion.trim();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 业务解码异常内部类二进制名后缀（原逻辑中直接重抛的异常类型） */
    private static final String DECODE_EXC_SUFFIX = "class_10944";

    /* 覆盖原 method_56425。逻辑与原版一致，仅多一步： */
    @Overwrite
    public Object method_56425(ByteBuf buf) {
        int netId = class_8703.method_53016(buf);
        int id = netId;
        // v1.1.9.0: 删掉 shouldRewrite(134) 分支。134 项表意味着 B 已按 1.21.8 工作
        // （ViaFabricPlus 把 selected-protocol-version 设到 1.21.7-1.21.8，收到的包 ID 本来
        // 就落在 A 端空间），此时再按 NET_TO_A 改写会把包整体错位,所以该分支从 v1.1.6.8 起
        // 恒为 false，连同 mapInbound 的 -1 DROP 一起删掉，只留下面 139 项表的 A→B 逆推。
        // ID 已读走，下面 codec 只解包体,换索引不需要改写缓冲区字节。
        if (com.twinproxypatch.handler.IdRewriteHandler.shouldRewriteNet(field_48578.size())) {
            // v1.1.6.8: B 端 139 项表（ViaFabricPlus 未接管、B 直连假服务器跳过 STATUS 的场景）。
            // 此时 D 透传的是 A 端 1.21.8 原始 ID，必须逆推成 B 端 ID，否则同号不同包：
            //   A 的 95（1.21.8 表另一个包）被 B 当成 spawn_position(1.21.9 的 95) 解码 → 直接断线。
            int mapped = com.twinproxypatch.handler.IdRewriteHandler.mapAtoNet(netId);
            if (mapped >= 0 && mapped != netId) {
                id = mapped;
            }
        }
        if (id < 0 || id >= field_48578.size()) {
            // v1.2.7.5: 越界不再断线。A 端发了 start_configuration 后 B 端切回配置态，
            // 包表从 139 缩到十几项，之后 A 端仍按 PLAY 发 107 这类 id，一抛就整条连接没了。
            // 这里吞掉这一包，让 B 端继续收后面的（配置态被拉回是上游丢包问题，另有规则拦）。
            try {
                long on = OOB_N.incrementAndGet();
                if (on <= 20) {
                    byte[] oob = snapshot(buf);
                    com.twinproxypatch.patch.PacketSink.dump("id-oob", id, "id" + id, oob);
                } else if (on % 5000 == 0) {
                    com.twinproxypatch.PatchLog.warn("id-oob n=" + on + " id=" + id + " size=" + field_48578.size());
                }
            } catch (Throwable ignored) {
            }
            buf.skipBytes(buf.readableBytes());
            com.twinproxypatch.ExitPacketTracker.onDecodeFailed(
                    id, null, new DecoderException("Packet id out of range: " + id));
            Object anyType = null;
            try {
                if (!field_48578.isEmpty())
                    anyType = accessor(field_48578.get(0), "comp_2229");
            } catch (Throwable ignored) {
            }
            if (anyType != null) {
                com.twinproxypatch.PatchLog.warn("decode: 包 id 越界已吞 id=" + id
                        + " 状态表=" + field_48578.size());
                return null;
            }
            throw new DecoderException("Packet id out of range: " + id);
        }
        scanLoginTable(field_48578);
        Object entry = field_48578.get(id);
        final int mark0 = buf.readerIndex();
        try {
            Object type = accessor(entry, "comp_2229");
            diagSeq(netId, id, type, buf);
            diagAddEntity(String.valueOf(type), buf);
            // EC 世界地图瓦片：包体不是 vanilla 结构（每包 6~9 万字节，字节值域也不像调色板索引），
            // B 端进解码器必崩。留样后整包丢，不再试解。
            if (type != null && String.valueOf(type).indexOf("map_item_data") >= 0) {
                byte[] mapRaw = null;
                try {
                    buf.readerIndex(mark0);
                    mapRaw = snapshot(buf);
                } catch (Throwable ignored) {
                }
                if (mapRaw != null) {
                    try {
                        com.twinproxypatch.patch.EcMapSink.accept(id, mapRaw);
                    } catch (Throwable ignored) {
                    }
                    try {
                        com.twinproxypatch.patch.PacketSink.count("map", String.valueOf(type), mapRaw.length);
                    } catch (Throwable ignored) {
                    }
                    // v1.3.2.2: 不再直接丢。先让转换器换成 B 端能解的空更新，
                    // 客户端至少收到"清空小地图"，而不是完全没有响应。
                    try {
                        byte[] conv = com.twinproxypatch.patch.DataTranslator
                                .rebuild(id, String.valueOf(type), mapRaw);
                        if (conv != null && conv.length > 0) {
                            Object again = ((net.minecraft.class_9139) accessor(entry, "comp_2228"))
                                    .decode(io.netty.buffer.Unpooled.wrappedBuffer(conv));
                            if (again != null) {
                                com.twinproxypatch.ExitPacketTracker.onDecoded(id, String.valueOf(type));
                                return again;
                            }
                        }
                    } catch (Throwable t) {
                        com.twinproxypatch.PatchLog.warn("xlate: 地图包转换失败 " + type + ": " + t);
                    }
                }
                buf.readerIndex(mark0);
                buf.skipBytes(buf.readableBytes());
                return null;
            }
            // EC ModUI：自定义通道 B 端原版解不了，认出来就吃掉，体交给 Renderer
            if (type != null && String.valueOf(type).indexOf("custom_payload") >= 0) {
                byte[] cpRaw = null;
                try {
                    buf.readerIndex(mark0);
                    cpRaw = snapshot(buf);
                } catch (Throwable ignored) {
                }
                if (cpRaw != null && cpRaw.length > 1) {
                    try {
                        if (com.twinproxypatch.patch.ModUiRelay.feed(cpRaw)) {
                            buf.readerIndex(mark0);
                            buf.skipBytes(buf.readableBytes());
                            return null;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                buf.readerIndex(mark0);
            }
            if (isDropType(id, type)) {
                // 规则命中的包先按原版结构认一遍，认得出就原样放行，别一律吞
                buf.readerIndex(mark0);
                byte[] conv = com.twinproxypatch.patch.DataTranslator
                        .attempt(id, String.valueOf(type), snapshot(buf));
                if (conv != null) {
                    try {
                        Object again = ((net.minecraft.class_9139) accessor(entry, "comp_2228"))
                                .decode(io.netty.buffer.Unpooled.wrappedBuffer(conv));
                        if (again != null) {
                            com.twinproxypatch.ExitPacketTracker.onDecoded(id, String.valueOf(type));
                            return again;
                        }
                    } catch (Throwable t) {
                        com.twinproxypatch.PatchLog.warn("xlate: 规则包转换后仍解不开 " + type + ": " + t);
                    }
                }
                // v1.3.2.2: attempt 认不出时先裸解一次原始包体。这四类包两端结构相同，
                // 能"正好读完"就说明没被魔改，直接放真包，别再白吞。
                try {
                    buf.readerIndex(mark0);
                    Object bare = ((net.minecraft.class_9139) accessor(entry, "comp_2228")).decode(buf);
                    if (bare != null && buf.readableBytes() == 0) {
                        com.twinproxypatch.ExitPacketTracker.onDecoded(id, String.valueOf(type));
                        return bare;
                    }
                } catch (Throwable t) {
                    com.twinproxypatch.PatchLog.warn("xlate: 裸解失败 " + type + ": " + t);
                }
                buf.readerIndex(mark0);
                try {
                    com.twinproxypatch.patch.PacketSink.dump("rule", id, String.valueOf(type), snapshot(buf));
                } catch (Throwable ignored) {
                }
                buf.skipBytes(buf.readableBytes());
                // v1.5.1: 不能返回 null,class_2543(原版 PacketDecoder) 拿到 null
                // 会调 packet.method_65080()(getType) 抛 NPE 断线。
                // 改返回"空实现包"：分发时 method_65081 no-op，等价吞包但对象形态合法。
                net.minecraft.class_2596 noop = com.twinproxypatch.NoopBridge.makeNoopOfType(type);
                if (noop != null)
                    return noop;
                return null;
            }
            // v1.1.8.4: chunk 自定义方块 id 占位（严格校验双结构，只在校验通过时落笔）
            // v1.3.2.0: A/B 结构不同的包必须在 decode 前处理。
            // AddEntity / SetEntityMotion / Explode / SpawnPosition 都不拼字节，直接按值造 B 的对象返回。
            /* v1.3.6.1: mark0 是 netId 读完后的指针，至少是 1，原来 `mark0 == 0` 恒假，
               add_entity / set_entity_motion 的按值重造从写进来那天就没跑过一次。
               后果：A 端 type id 原样进 B 端注册表，两端字母序有 6 个新增实体插在中途，
               169/171 之后的类型全错位（69=item 被 B 端当成 interaction，155 的 NPC 落到
               A 端根本不存在的号上），所以 NPC 看不到、掉落物变成看不见的交互实体。 */
            /* v1.3.6.5: 原来条件里还挂着 mark0 == 0（恒假），且只放行 add_entity / set_entity_motion，
               把 recodeByObject 里已经写好的 explode / spawn_position 两个分支关在门外，
               等于“按值重造”只生效了一半。改成四类平铺，不认识的名字自然走原路。 */
            String tn0 = type == null ? "" : String.valueOf(type);
            boolean objectRecode = tn0.indexOf("add_entity") >= 0
                    || tn0.indexOf("set_entity_motion") >= 0
                    || tn0.indexOf("explode") >= 0
                    || tn0.indexOf("spawn_position") >= 0;
            if (objectRecode) {
                Object recoded = recodeByObject(type, buf);
                if (recoded != null) {
                    com.twinproxypatch.ExitPacketTracker.onDecoded(id, String.valueOf(type));
                    return recoded;
                }
            }
            blockIdRemap(type, buf);
            Object codec = accessor(entry, "comp_2228");
            if (codec == null)
                throw new DecoderException("Failed to decode packet '" + String.valueOf(type) + "': no codec");
            // 诊断（临时）：注册表/标签包留一份原始包体字节，用来和 1.21.11 解码器对照
            byte[] diagSnap = null;
            String diagType = null;
            try {
                String tn = String.valueOf(type);
                if (tn.indexOf("registry_data") >= 0 || tn.indexOf("update_tags") >= 0) {
                    int n = buf.readableBytes();
                    if (n > 0 && n <= (8 << 20)) {
                        diagSnap = new byte[n];
                        buf.getBytes(buf.readerIndex(), diagSnap);   // 不改 readerIndex
                        diagType = tn;
                    }
                }
            } catch (Throwable ignored) {
            }
            Object decoded = ((net.minecraft.class_9139) codec).decode(buf);
            if (buf.isReadable()) {
                /* v1.3.1.11: 原版这里会抛 "larger than expected"，Overwrite 时丢了。
                   剩字节 = id 与实际包体不符（EC 用错槽位发 JoinGame），先按 login 重解；
                   兜不住就整包丢，别让解了一半的垃圾对象进 handler 触发协议错误。 */
                int rest = buf.readableBytes();
                buf.readerIndex(mark0);
                // 大包（chunk 之类）不拷、不试 login codec，省解码线程的 CPU
                int bodyLen = buf.readableBytes();
                byte[] whole = bodyLen <= 4096 ? snapshot(buf) : null;
                Object lf = whole != null ? loginFix(id, whole) : null;
                if (lf != null) {
                    if (diagSnap != null) diagDump(netId, diagType, lf, diagSnap);
                    return lf;
                }
                // 高频错包不再逐条打日志+dump：A 进世界后每秒上千条，同步写盘会把
                // 解码线程拖死，连带 D 的 writeAndFlush 阻塞、position 发不出去。
                long mn = MISMATCH_N.incrementAndGet();
                if (mn <= 20 || mn % 5000 == 0)
                    com.twinproxypatch.PatchLog.warn("decode-mismatch n=" + mn + " id=" + id + " "
                            + String.valueOf(type) + " 剩余 " + rest + "B，整包丢弃 len="
                            + (whole == null ? -1 : whole.length));
                buf.skipBytes(buf.readableBytes());
                return null;
            }
            if (diagSnap != null) diagDump(netId, diagType, decoded, diagSnap);
            // v1.1.1.0: 断线定位,记录最后收到的包 ID + 名字
            com.twinproxypatch.ExitPacketTracker.onDecoded(id, String.valueOf(type));
            return decoded;
        } catch (Exception e) {
            // v1.1.8.9: 失败分支统一取一次 type，后续几个容错分支共用。
            // 原来 remove_mob_effect 用 id == 76 硬编码,76 只在 139 项表下成立，
            // 换表长或换版本时会把别的包当成它吞掉（而且看不清是谁被吞）。
            Object type = accessor(entry, "comp_2229");
            String typeName = String.valueOf(type);
            // 先取一份原始包体：后面 rebuild/砍尾/留样都用它
            byte[] raw = null;
            try {
                buf.readerIndex(mark0);
                raw = snapshot(buf);
            } catch (Throwable ignored) {
            }
            dumpSwallowed(typeName, raw);
            // 解不出来的包先让 DataTranslator 翻成 B 端能解的结构，翻完再解一次；翻不出来才走下面的吞包分支
            try {
                byte[] rebuilt = com.twinproxypatch.patch.DataTranslator
                        .rebuild(id, typeName, raw);
                if (rebuilt != null && rebuilt.length > 0) {
                    Object again = ((net.minecraft.class_9139) accessor(entry, "comp_2228"))
                            .decode(io.netty.buffer.Unpooled.wrappedBuffer(rebuilt));
                    if (again != null) {
                        com.twinproxypatch.ExitPacketTracker.onDecoded(id, typeName);
                        com.twinproxypatch.PatchLog.info("xlate: 转换后解码成功 id=" + id
                                + " " + typeName + " len=" + rebuilt.length + " (原 " + e + ")");
                        return again;
                    }
                }
            } catch (Throwable t) {
                com.twinproxypatch.PatchLog.warn("xlate: 转换重试失败 " + typeName + ": " + t);
            }
            buf.readerIndex(mark0);
            // 尾部多字段：EC 在标准包后追加字段，B 端 codec 读完就报错。逐字节砍尾重试，砍到能解就发真包
            if (raw != null && raw.length > 0) {
                Object trimmed = trimTry(id, typeName, entry, raw);
                if (trimmed != null)
                    return trimmed;
            }
            buf.readerIndex(mark0);
            // v1.8.10: remove_mob_effect 解码失败 → 吞包兜底，连接不断
            if (typeName.indexOf("remove_mob_effect") >= 0) {
                com.twinproxypatch.PatchLog.warn("remove_mob_effect decode failed, swallowing (type="
                        + typeName + "): " + e);
                com.twinproxypatch.patch.PacketSink.dump("mob-effect", id, typeName, raw);
                buf.skipBytes(buf.readableBytes());
                return null;
            }
            // v1.2.9.9: 网易负 id 地图包的包体是自研小地图数据，跟 vanilla 结构对不上，
            // 解码崩的方式一次一个（NegativeArraySize / ByteArray bigger than allowed / NBT）。
            // 按类型兜底，什么异常都吞，别再逐个异常打地鼠。地图丢了只影响手上那张图。
            if (typeName.indexOf("map_item_data") >= 0) {
                com.twinproxypatch.PatchLog.warn("decode failed (map), swallowing type="
                        + typeName + " remain=" + buf.readableBytes() + ": " + e);
                com.twinproxypatch.patch.PacketSink.dump("map-fail", id, typeName, raw);
                buf.skipBytes(buf.readableBytes());
                return null;
            }
            // v1.0.9.5: 短包类解码失败（网易魔改短结构/Via 转换残缺：字段声明 > 实际字节）
            // → 吞包保连接。这类包为显示/同步类魔改结构，丢了不影响登录与核心状态。
            if (isShortPacketError(e)) {
                long sn = SHORT_N.incrementAndGet();
                if (sn <= 20 || sn % 5000 == 0)
                    com.twinproxypatch.PatchLog.warn("decode failed (short packet) n=" + sn + ", swallowing type="
                            + typeName + " id=" + id + " remain=" + buf.readableBytes() + ": " + e);
                buf.skipBytes(buf.readableBytes());
                return null;
            }
            // v1.2.9.7: NBT 解析失败（class_8911 "Loading NBT data"）→ 吞包保连接。
            // 实机：A 端 map_item_data(44) 映射到 B 端 49，包体已是 NBT 结构，读不出来直接抛，
            // 以前穿过所有容错分支重抛成 DecoderException → "网络协议错误"整条断线。
            // 地图数据丢了只影响手上那张地图的显示，登录与世界状态不受影响。
            if (isNbtError(e) && !isCriticalType(typeName)) {
                com.twinproxypatch.PatchLog.warn("decode failed (nbt), swallowing type="
                        + typeName + " remain=" + buf.readableBytes() + ": " + e);
                com.twinproxypatch.patch.PacketSink.dump("nbt", id, typeName, raw);
                buf.skipBytes(buf.readableBytes());
                return null;
            }
            // v1.1.6.8: 字段错位型失败（跨版本包体与解码器字段表不匹配）,只吞这一个包保连接。
            // 实机两种形态：
            //   DecoderException: Not enough bytes in buffer, expected 154, but got 2
            //   class_151: Non [a-z0-9/._-] character in path of location: minecraft:#AAAAAA
            // 前者是长度字段读成了别的数，后者是 ResourceLocation 读进了文本/颜色串，
            // 同属"包体与声明字段不对应"，无法靠剩余字节容忍修好，只能整体丢弃。
            if (isMalformedFieldError(e)) {
                long fn = MALFORMED_N.incrementAndGet();
                if (fn <= 20) {
                    com.twinproxypatch.PatchLog.warn("decode failed (malformed field), swallowing type="
                            + typeName + " id=" + id + " remain=" + buf.readableBytes() + ": " + e);
                    com.twinproxypatch.patch.PacketSink.dump("malformed", id, typeName, raw);
                } else if (fn % 5000 == 0) {
                    com.twinproxypatch.PatchLog.warn("decode failed (malformed field) n=" + fn
                            + " type=" + typeName + " id=" + id);
                }
                buf.skipBytes(buf.readableBytes());
                return null;
            }
            // 吸收解不出的包。核心状态包照旧重抛，其余一律吞，别让一条魔改包踢人
            if (absorbUnknown() && !isCoreType(typeName)) {
                if (ABSORB_SEEN.add(typeName)) {
                    com.twinproxypatch.PatchLog.warn("absorb: 吸收解不出的包 type=" + typeName
                            + " id=" + id + " remain=" + buf.readableBytes() + ": " + e);
                    com.twinproxypatch.patch.PacketSink.dump("absorb", id, typeName, raw);
                }
                buf.skipBytes(buf.readableBytes());
                return null;
            }
            // v1.1.1.0: 断线定位,重抛/包装前记录失败包 ID + 名字 + 异常
            com.twinproxypatch.ExitPacketTracker.onDecodeFailed(
                    id, type != null ? typeName : null, e);
            if (isDecodingException(e))
                throw e;
            throw new DecoderException(
                "Failed to decode packet '" + typeName + "'", e);
        }
    }

    /* 砍尾上限：EC 一般只多塞几个字段，16 字节足够覆盖 */
    private static final int TRIM_MAX = 16;
    private static final java.util.Set<String> TRIM_SEEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<String> SWALLOW_SEEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /* 从尾部逐字节砍，砍到 codec 能解为止；成功就返回真包，失败安静回退 */
    private static Object trimTry(int id, String tn, Object entry, byte[] body) {
        Object codec;
        try {
            codec = accessor(entry, "comp_2228");
        } catch (Throwable t) {
            return null;
        }
        if (codec == null)
            return null;
        int max = Math.min(TRIM_MAX, body.length);
        for (int cut = 1; cut <= max; cut++) {
            byte[] t = java.util.Arrays.copyOf(body, body.length - cut);
            try {
                Object again = ((net.minecraft.class_9139) codec)
                        .decode(io.netty.buffer.Unpooled.wrappedBuffer(t));
                if (again != null) {
                    com.twinproxypatch.ExitPacketTracker.onDecoded(id, tn);
                    if (TRIM_SEEN.add(tn))
                        com.twinproxypatch.PatchLog.info("trim: 砍尾 " + cut + "B 后解通 id=" + id
                                + " " + tn + " 原长=" + body.length);
                    return again;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /* 解码失败先记一笔统计，具体样本由各吞包分支按原因落盘 */
    private static void dumpSwallowed(String tn, byte[] body) {
        if (tn == null || body == null || body.length == 0)
            return;
        try {
            com.twinproxypatch.patch.PacketSink.count("decode-fail", tn, body.length);
        } catch (Throwable ignored) {
        }
    }

    /* 解不出必须重抛的核心状态包：吞了会卡加载、卡位置、血条错乱 */
    private static final String[] CORE_TYPES = new String[]{
        "login", "join_game", "respawn", "player_position", "set_health",
        "level_chunk", "registry_data", "update_tags", "synchronize_tags", "custom_payload"
    };

    private static final java.util.Set<String> ABSORB_SEEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static boolean isCoreType(String tn) {
        if (tn == null)
            return true;
        for (String t : CORE_TYPES)
            if (tn.indexOf(t) >= 0)
                return true;
        return false;
    }

    private static boolean absorbUnknown() {
        try {
            com.twinproxypatch.PatchConfig c = com.twinproxypatch.PatchConfig.CURRENT;
            return c == null || c.netease == null || c.netease.absorbUnknown;
        } catch (Throwable t) {
            return true;
        }
    }

    /** v1.1.8.5: 单块/批量更新包计数（block_change / multi_block_change） */
    private static final java.util.concurrent.atomic.AtomicLong BLOCK_UPDATE_PKTS =
            new java.util.concurrent.atomic.AtomicLong();

    /* v1.1.8.4: chunk 包体里的自定义方块 id → 泥土（等长改写）。 */
    /* v1.3.2.0: Explode / SpawnPosition 结构换得太大，拼字节必崩。
       按 A 的结构把值读出来，直接用 B 的构造器造对象；不认识的包返回 null 走原路。 */
    private static Object recodeByObject(Object type, ByteBuf buf) {
        if (type == null)
            return null;
        String tn = String.valueOf(type);
        int mark = buf.readerIndex();
        try {
            if (tn.indexOf("add_entity") >= 0) {
                Object p = com.twinproxypatch.patch.DataTranslator.addEntity(snapshot(buf));
                // v1.3.6.1: 造完对象必须把包体读空，否则剩余字节留给下一个包，Netty 会连环错位
                if (p != null) buf.skipBytes(buf.readableBytes());
                return p;
            }
            if (tn.indexOf("set_entity_motion") >= 0) {
                Object p = com.twinproxypatch.patch.DataTranslator.motion(snapshot(buf));
                if (p != null) buf.skipBytes(buf.readableBytes());
                return p;
            }
            if (tn.indexOf("explode") >= 0) {
                if (buf.readableBytes() < 25) {
                    buf.readerIndex(mark);
                    return null;
                }
                double x = buf.readDouble(), y = buf.readDouble(), z = buf.readDouble();
                boolean hasKb = buf.readBoolean();
                // B 端要的是方块的向量中心（Optional<Vec3>），A 给的还是方块坐标
                java.util.Optional<net.minecraft.class_243> opt = java.util.Optional.empty();
                if (hasKb && buf.readableBytes() >= 8) {
                    long v = buf.readLong();
                    int bx = (int) (v >> 38);
                    int by = (int) (v << 52 >> 52);
                    int bz = (int) (v << 26 >> 38);
                    opt = java.util.Optional.of(new net.minecraft.class_243(bx + 0.5, by + 0.5, bz + 0.5));
                }
                buf.skipBytes(buf.readableBytes());
                // A: center + Optional<BlockPos> + Particle + Sound
                // B: center + radius + blockCount + Optional + Particle + Sound + WeightedList
                return new net.minecraft.class_2664(
                        new net.minecraft.class_243(x, y, z), 4.0f, 0, opt,
                        net.minecraft.class_2398.field_11236,
                        net.minecraft.class_3417.field_15152,
                        net.minecraft.class_6012.method_34990());
            }
            if (tn.indexOf("spawn_position") >= 0) {
                if (buf.readableBytes() < 12) {
                    buf.readerIndex(mark);
                    return null;
                }
                net.minecraft.class_2338 pos = net.minecraft.class_2338.method_10092(buf.readLong());
                float angle = buf.readFloat();
                buf.skipBytes(buf.readableBytes());
                net.minecraft.class_5321 dim = null;
                try {
                    net.minecraft.class_310 mc = net.minecraft.class_310.method_1551();
                    if (mc != null && mc.field_1687 != null)
                        dim = mc.field_1687.method_27983();
                } catch (Throwable ignored) {
                }
                if (dim == null) {
                    buf.readerIndex(mark);
                    return null;
                }
                // A: BlockPos + float angle；B: RespawnData(GlobalPos, yaw, pitch)
                Object rd = net.minecraft.class_5217.class_12064.method_74895(dim, pos, angle, 0.0f);
                return new net.minecraft.class_2759((net.minecraft.class_5217.class_12064) rd);
            }
        } catch (Throwable t) {
            com.twinproxypatch.PatchLog.warn("recode: " + tn + " 失败: " + t);
        }
        // v1.3.6.5: 造不出来就把包体位置退回原位，交给原版解码器按原样读，
        // 否则读了一半的 readerIndex 会留给 decode，整条流从这条包开始错位
        buf.readerIndex(mark);
        return null;
    }
    private static void blockIdRemap(Object type, ByteBuf buf) {
        if (type == null)
            return;
        String tn = String.valueOf(type);
        if (tn.indexOf("level_chunk_with_light") < 0) {
            // v1.1.8.5: 单块/批量更新包的量级统计,这些包里的自定义 id 靠 byId 钩子兜底，
            // 有了计数才能判断"不是泥土"的方块到底是从 chunk 来的还是这些增量包来的
            // v1.1.8.7: 除 block_change / multi_block_change，1.21.11 还有 section_blocks_update，
            // 三种增量包都可能夹自定义方块 id，计数统一到"增量方块更新包"。
            if (tn.indexOf("block_change") >= 0 || tn.indexOf("blocks_update") >= 0) {
                long n = BLOCK_UPDATE_PKTS.incrementAndGet();
                if (n % 128 == 0)
                    com.twinproxypatch.PatchLog.info("blockpkt: 增量方块更新包 " + n + " 个（" + tn + "）");
                // v1.1.9.4: 增量包里的自定义 state id 等长改写（编解码前，结构校验不过则不动）
                try {
                    int blen = buf.readableBytes();
                    if (blen > 8 && blen <= (256 << 10)) {
                        byte[] bbody = new byte[blen];
                        buf.getBytes(buf.readerIndex(), bbody);
                        if (com.twinproxypatch.patch.ChunkIdRemap.remapBlockUpdates(tn, bbody))
                            buf.setBytes(buf.readerIndex(), bbody);
                    }
                } catch (Throwable t) {
                    com.twinproxypatch.PatchLog.warn("blockremap: 入口异常，原样透传: " + t);
                }
            }
            return;
        }
        int len = buf.readableBytes();
        // v1.1.8.6: 计数先记，长度不合条件的包也要计入，否则包数偏低
        com.twinproxypatch.patch.ChunkIdRemap.reportIfNeeded();
        if (len < 64 || len > (8 << 20))
            return;
        try {
            byte[] body = new byte[len];
            buf.getBytes(buf.readerIndex(), body);
            if (com.twinproxypatch.patch.ChunkIdRemap.handle(tn, body))
                buf.setBytes(buf.readerIndex(), body);
        } catch (Throwable t) {
            com.twinproxypatch.PatchLog.warn("chunkremap: 入口异常，原样透传: " + t);
        }
    }

    /** v1.0.9.5: 短包类异常识别（IndexOutOfBounds 或"字段长度超过可读字节"） */
    private static boolean isShortPacketError(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            if (cur instanceof IndexOutOfBoundsException) {
                return true;
            }
            // v1.2.9.8: NegativeArraySizeException 同属长度字段读成垃圾。
            // 实机 map_item_data(id=-5) 的 NBT byte array 长度读成 -1976786293，
            // 以前三条吞包分支都不认，直接重抛断线。
            if (cur instanceof NegativeArraySizeException) {
                return true;
            }
            String m = cur.getMessage();
            if (m != null && (m.contains("exceeds writerIndex") || m.contains("fewer than readable")
                    || m.contains("Length is fewer"))) {
                return true;
            }
        }
        return false;
    }

    /** v1.2.9.7: NBT 解析失败识别（class_8911 / "Loading NBT data"） */
    private static boolean isNbtError(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            String n = cur.getClass().getName();
            if (n != null && n.endsWith("class_8911"))
                return true;
            String m = cur.getMessage();
            if (m != null && m.contains("Loading NBT data"))
                return true;
        }
        return false;
    }

    /** 注册表 / 标签 / 区块丢不起，NBT 失败不在这里吞，走各自原有分支 */
    private static boolean isCriticalType(String typeName) {
        if (typeName == null)
            return true;
        return typeName.indexOf("registry_data") >= 0
                || typeName.indexOf("update_tags") >= 0
                || typeName.indexOf("level_chunk") >= 0;
    }

    /** v1.1.6.8: 字段错位型异常识别,包体字段与解码器声明不符（长度错读 / 资源名读进文本） */
    private static boolean isMalformedFieldError(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            String m = cur.getMessage();
            if (m == null) continue;
            if (m.contains("Not enough bytes in buffer")
                    || m.contains("character in path of location")
                    || m.contains("is bigger than allowed")
                    || m.contains("Non [a-z0-9/._-]")
                    // v1.1.7.1: set_entity_data 的 serializer id 读成垃圾值（33554431=0x1FFFFFF）
                    // 1.21.11 在 EntityDataSerializers 抛 "Unknown serializer type"，
                    // 该包已不可还原，整包丢弃（丢一次实体外观，连接继续）
                    || m.contains("Unknown serializer type")
                    // v1.2.7.6: 网易魔改 Component（set_title_text 等）到 1.21.11 变成
                    // "Failed to parse either. First: Not a string; Second: Not a list: 8530..."，
                    // DataResult 层就报错，同属包体对不上解码器，整包丢弃不断线。
                    || m.contains("Not a string")
                    || m.contains("Not a list")
                    || m.contains("Not a map")
                    || m.contains("Not a compound")
                    || m.contains("Failed to parse either")) {
                return true;
            }
        }
        return false;
    }

    /** record accessor 反射调用：comp_2228() / comp_2229() */
    private static Object accessor(Object entry, String name) {
        try {
            java.lang.reflect.Method m = entry.getClass().getMethod(name);
            return m.invoke(entry);
        } catch (Throwable t) {
            return null;
        }
    }

    /* 构造一个"空实现"的包对象：getType() 返回原 PacketType， */
    private static net.minecraft.class_2596 makeNoopPacket(Object type) {
        final net.minecraft.class_9145 t = (net.minecraft.class_9145) type;
        return new net.minecraft.class_2596() {
            @Override
            public net.minecraft.class_9145 method_65080() {
                return t;
            }

            @Override
            public void method_65081(net.minecraft.class_2547 handler) {
                // no-op：该包被吞，客户端不处理世界边界更新
            }
        };
    }

    /** 原逻辑：解码过程中产生的业务异常（class_10944）直接重抛，不包装 */
    private static boolean isDecodingException(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            String n = cur.getClass().getName();
            if (n != null && n.endsWith(DECODE_EXC_SUFFIX))
                return true;
        }
        return false;
    }
}
