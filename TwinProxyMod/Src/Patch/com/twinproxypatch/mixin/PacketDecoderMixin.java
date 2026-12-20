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
            java.io.File dir = new java.io.File("logs/twinproxy_diag");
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

    /* v1.1.7.4 诊断：把进入解码器的前 120 个包按顺序记一行（id / 类型名 / 包体长度 / 前 16 字节）。 */
    private static final java.util.concurrent.atomic.AtomicInteger DIAG_SEQ =
            new java.util.concurrent.atomic.AtomicInteger();

    private static void diagSeq(int id, Object type, ByteBuf buf) {
        if (DIAG_SEQ.get() >= 120)
            return;
        int n = DIAG_SEQ.incrementAndGet();
        try {
            com.twinproxypatch.PatchLog.info("[seq] #" + n + " id=" + id + " type=" + type
                    + " len=" + buf.readableBytes() + " head=" + headHex(buf, 16));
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
            com.twinproxypatch.GeoEntityMap.record(e[0], t[0]);
            Integer old = AE_IDS.get(t[0]);
            AE_IDS.put(t[0], old == null ? 1 : old + 1);
            int n = AE_N.incrementAndGet();
            if (n <= 60) {
                com.twinproxypatch.PatchLog.info("addent: 类型=" + t[0] + " 第" + n + "个");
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
                return makeNoopPacket(anyType);
            }
            throw new DecoderException("Packet id out of range: " + id);
        }
        Object entry = field_48578.get(id);
        try {
            Object type = accessor(entry, "comp_2229");
            diagSeq(id, type, buf);
            diagAddEntity(String.valueOf(type), buf);
            if (isDropType(id, type)) {
                buf.skipBytes(buf.readableBytes());
                // v1.5.1: 不能返回 null,class_2543(原版 PacketDecoder) 拿到 null
                // 会调 packet.method_65080()(getType) 抛 NPE 断线。
                // 改返回"空实现包"：分发时 method_65081 no-op，等价吞包但对象形态合法。
                return makeNoopPacket(type);
            }
            // v1.1.8.4: chunk 自定义方块 id 占位（严格校验双结构，只在校验通过时落笔）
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
            // v1.8.10: remove_mob_effect 解码失败 → 吞包兜底，连接不断
            if (typeName.indexOf("remove_mob_effect") >= 0) {
                com.twinproxypatch.PatchLog.warn("remove_mob_effect decode failed, swallowing (type="
                        + typeName + "): " + e);
                buf.skipBytes(buf.readableBytes());
                return makeNoopPacket(type);
            }
            // v1.2.9.9: 网易负 id 地图包的包体是自研小地图数据，跟 vanilla 结构对不上，
            // 解码崩的方式一次一个（NegativeArraySize / ByteArray bigger than allowed / NBT）。
            // 按类型兜底，什么异常都吞，别再逐个异常打地鼠。地图丢了只影响手上那张图。
            if (typeName.indexOf("map_item_data") >= 0) {
                com.twinproxypatch.PatchLog.warn("decode failed (map), swallowing type="
                        + typeName + " remain=" + buf.readableBytes() + ": " + e);
                buf.skipBytes(buf.readableBytes());
                return makeNoopPacket(type);
            }
            // v1.0.9.5: 短包类解码失败（网易魔改短结构/Via 转换残缺：字段声明 > 实际字节）
            // → 吞包保连接。这类包为显示/同步类魔改结构，丢了不影响登录与核心状态。
            if (isShortPacketError(e)) {
                com.twinproxypatch.PatchLog.warn("decode failed (short packet), swallowing type="
                        + typeName + " remain=" + buf.readableBytes() + ": " + e);
                buf.skipBytes(buf.readableBytes());
                return makeNoopPacket(type);
            }
            // v1.2.9.7: NBT 解析失败（class_8911 "Loading NBT data"）→ 吞包保连接。
            // 实机：A 端 map_item_data(44) 映射到 B 端 49，包体已是 NBT 结构，读不出来直接抛，
            // 以前穿过所有容错分支重抛成 DecoderException → "网络协议错误"整条断线。
            // 地图数据丢了只影响手上那张地图的显示，登录与世界状态不受影响。
            if (isNbtError(e) && !isCriticalType(typeName)) {
                com.twinproxypatch.PatchLog.warn("decode failed (nbt), swallowing type="
                        + typeName + " remain=" + buf.readableBytes() + ": " + e);
                buf.skipBytes(buf.readableBytes());
                return makeNoopPacket(type);
            }
            // v1.1.6.8: 字段错位型失败（跨版本包体与解码器字段表不匹配）,只吞这一个包保连接。
            // 实机两种形态：
            //   DecoderException: Not enough bytes in buffer, expected 154, but got 2
            //   class_151: Non [a-z0-9/._-] character in path of location: minecraft:#AAAAAA
            // 前者是长度字段读成了别的数，后者是 ResourceLocation 读进了文本/颜色串，
            // 同属"包体与声明字段不对应"，无法靠剩余字节容忍修好，只能整体丢弃。
            if (isMalformedFieldError(e)) {
                com.twinproxypatch.PatchLog.warn("decode failed (malformed field), swallowing type="
                        + typeName + " remain=" + buf.readableBytes() + ": " + e);
                buf.skipBytes(buf.readableBytes());
                return makeNoopPacket(type);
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

    /** v1.1.8.5: 单块/批量更新包计数（block_change / multi_block_change） */
    private static final java.util.concurrent.atomic.AtomicLong BLOCK_UPDATE_PKTS =
            new java.util.concurrent.atomic.AtomicLong();

    /* v1.1.8.4: chunk 包体里的自定义方块 id → 泥土（等长改写）。 */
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
