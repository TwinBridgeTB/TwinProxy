package com.twinproxypatch.agent;

import com.twinproxypatch.ExitPacketTracker;
import com.twinproxypatch.hotreload.PatchStrategy;
import com.twinproxypatch.hotreload.StrategyGateway;
import com.twinproxypatch.PatchConfig;
import com.twinproxypatch.PatchCore;
import com.twinproxypatch.PatchLog;
import com.twinproxypatch.policy.McMapper;
import com.twinproxypatch.policy.PacketFilterAction;
import com.twinproxypatch.policy.PacketFilterRuleSet;
import com.twinproxypatch.TwinProxyPatch;
import com.twinproxypatch.ViaErrorTolerance;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandler.Sharable;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.DecoderException;
import io.netty.util.ReferenceCountUtil;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

// ==================== Hook.java ====================
public final class Hook {

    private static volatile boolean initDone = false;
    private static final String DECODE_EXC_SUFFIX = "class_10944";
    // v1.5.0: 未知包 ID 明细 dump 文件（便于离线对照网易魔改包格式）
    private static final String UNKNOWN_DUMP_FILE = "twinproxy-unknown-ids.txt";
    // v1.0.8.2: onTick 高频调用,异常只记录首次，避免刷屏
    private static final java.util.concurrent.atomic.AtomicBoolean TICK_ERROR_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    // v1.1.2.0: 包 ID 反向映射日志节流,改写是每包热点路径，只打前 40 条明细
    private static final java.util.concurrent.atomic.AtomicInteger IDRW_LOGGED =
            new java.util.concurrent.atomic.AtomicInteger(0);

    private Hook() {
    }

    private static void initOnce() {
        if (initDone) {
            return;
        }
        synchronized (Hook.class) {
            if (initDone) {
                return;
            }
            initDone = true;
            try {
                PatchConfig.load();
                // v1.0.8.5: Vape Mapper 借鉴,版本映射表外置覆盖（twinproxypatch-mappings.json）
                try {
                    java.nio.file.Path cf = PatchConfig.configFile();
                    McMapper.loadFromFile(cf != null && cf.getParent() != null ? cf.getParent() : null);
                } catch (Throwable ignored) {
                    // 映射覆盖加载失败不影响主流程（用内置默认映射）
                }
                PatchLog.init(PatchConfig.CURRENT.log != null ? PatchConfig.CURRENT.log.path : null);
                PatchLog.info("========================================");
                PatchLog.info("TwinProxyPatch Agent v" + TwinProxyPatch.VERSION + " (JavaAgent) 启动");
                PatchLog.info("日志路径: " + PatchLog.logFilePath());
                ViaErrorTolerance.forceIgnorePacketTranslationErrors();
                if (PatchConfig.CURRENT.protocol.logInfo) {
                    PatchCore.logProtocolInfo();
                }
                PatchLog.info("容错: 注册表=" + (PatchCore.skipRegistryEnabled() ? "开" : "关")
                        + " | 标签=" + (PatchCore.skipTagsEnabled() ? "开" : "关")
                        + " | 踢人翻译=" + (PatchCore.shouldTranslateKick() ? "开" : "关"));
                PatchLog.info("hotreload: 策略=" + StrategyGateway.status());
                // v1.0.8.6: 启动热重载守护（扫描 hotload 目录策略插件）
                StrategyGateway.ensureStarted();
                PatchLog.info("========================================");
            } catch (Throwable t) {
                try {
                    PatchLog.warn("Agent init failed: " + t);
                } catch (Throwable ignored) {
                    // 日志系统本身不可用时的兜底,无法再记录，保持静默
                }
            }
        }
    }

    public static void onTick(Object self) {
        initOnce();
        try {
            PatchCore.drainRenderTasks();
            // v1.4.1: Agent 版同样享受配置热重载（每 32 帧节流在 PatchCore 内部）
            PatchCore.onRenderTick();
        } catch (Throwable t) {
            // v1.0.8.2: 每帧高频路径,只记录首个异常，避免刷屏掩盖真实问题
            if (TICK_ERROR_LOGGED.compareAndSet(false, true)) {
                PatchLog.warn("Hook.onTick 异常（仅记录首次，后续静默）: " + t);
            }
        }
    }

    public static void onPipeline(Object self, Object pipeline) {
        initOnce();
        try {
            io.netty.channel.ChannelPipeline p = (io.netty.channel.ChannelPipeline) pipeline;
            // v1.0.9.6: Via 前守卫,先加在末尾，handlerAdded 内探测 Via 解码器后
            // 自动前移到其前面（兼容 ViaFabricPlus 后注入管道的场景）
            if (p.get("twinproxy-via-guard") == null) {
                p.addLast("twinproxy-via-guard", new TwinProxyViaGuard());
                PatchLog.info("pipeline: via-guard installed");
            }
        } catch (Throwable t) {
            PatchLog.error("pipeline cleanup failed: " + t);
        }
    }

    /* v1.3.1.6: EC 地图包整包丢弃。MapId 定长 int32、尾部数万字节无消费方，
       严格解码必错位，进 1.21.11 解码器就断线。丢之前存一份样本。 */
    private static final int MAP_DUMP_MAX = Integer.getInteger("twinproxy.ecmap.max", 32);
    private static final java.util.concurrent.atomic.AtomicInteger MAP_DUMPED =
            new java.util.concurrent.atomic.AtomicInteger(0);

    private static void dumpEcMap(ByteBuf buf, int id) {
        try {
            int len = buf.readableBytes();
            if (len <= 0 || MAP_DUMPED.incrementAndGet() > MAP_DUMP_MAX) {
                return;
            }
            byte[] raw = new byte[len];
            buf.getBytes(buf.readerIndex(), raw);
            String base = PatchLog.logDir();
            if (base == null || base.isEmpty()) {
                base = "logs";
            }
            java.io.File d = new java.io.File(base + "\\twinproxy_diag\\ecmap");
            if (!d.isDirectory() && !d.mkdirs()) {
                return;
            }
            java.io.File f = new java.io.File(d,
                    "map_" + id + "_" + len + "_" + System.currentTimeMillis() + ".bin");
            try (java.io.FileOutputStream os = new java.io.FileOutputStream(f)) {
                os.write(raw);
            }
            PatchLog.info("ecmap: dump " + f.getName());
        } catch (Throwable t) {
            PatchLog.warn("ecmap: dump 失败 " + t);
        }
    }

    /* v1.3.1.8: 所有被吞的包统一留样，reason 标明拦截点，读指针不动 */
    static void dumpDrop(String reason, int id, String type, ByteBuf buf) {
        try {
            int n = buf.readableBytes();
            if (n <= 0)
                return;
            byte[] b = new byte[n];
            buf.getBytes(buf.readerIndex(), b);
            com.twinproxypatch.patch.PacketSink.dump(reason, id, type == null ? "unknown" : type, b);
        } catch (Throwable ignored) {
        }
    }

    public static Object decode(Object self, Object bufObj) throws Exception {
        initOnce();
        ByteBuf buf = (ByteBuf) bufObj;
        int id = -1;
        Object entry = null;
        String typeName = null;  // v1.1.1.0: 提到 try 外,catch 重抛前要给断线定位记录用
        try {
            // v1.0.8.6: 内层包 Entry 表字段名走映射表（field_entry_table），
            // 不再硬编码 field_48578,与 twinproxypatch-mappings.json 外置覆盖一致
            Field f = self.getClass().getDeclaredField(McMapper.get("field_entry_table"));
            f.setAccessible(true);
            List<?> entries = (List<?>) f.get(self);
            int netId = net.minecraft.class_8703.method_53016(buf);
            id = netId;
            // v1.1.9.0: 删掉 shouldRewrite(134) 分支（恒 false，134 项表下收到的已是 A 端 ID，
            // 再改写会整体错位），连同 mapInbound 的 -1 DROP 路径。只保留 139 项表的 A→B 逆推。
            // ID 已在此处读走，下面 codec 只解包体，所以换表索引不需要改写缓冲区字节。
            if (com.twinproxypatch.handler.IdRewriteHandler.shouldRewriteNet(entries.size())) {
                // v1.1.6.8: B 端 139 项表且 Via 未接管（B 跳过 STATUS 直连假服务器）时，
                // D 透传的 A 端 1.21.8 ID 必须逆推成 B 端 ID，否则同号不同包直接断线：
                //   实机 id=95 type=set_default_spawn_position 期望 154 字节只得 2 字节。
                int mapped = com.twinproxypatch.handler.IdRewriteHandler.mapAtoNet(netId);
                if (mapped >= 0 && mapped != netId) {
                    id = mapped;
                    if (IDRW_LOGGED.getAndIncrement() < 40) {
                        PatchLog.info("idrw: REWRITE(A->B) " + netId + " -> " + mapped);
                    }
                }
            }
            if (id < 0 || id >= entries.size()) {
                // v1.4.1: 未知包 ID 去重记录,网易魔改协议新增/越界 ID 全量打印一次，
                // 便于用户对照原版协议表排查魔改差异（用户偏好：从日志找包格式问题）
                // v1.0.8.6: 去重/上限逻辑迁移到默认策略，插件可覆盖（logUnknownId）
                // v1.0.8.6: id<0（VarInt 读取失败/非法）不记录,此前会记一条
                // 误导性的"未知包 ID=-1"，污染日志诊断
                if (id >= 0 && StrategyGateway.active().logUnknownId(id, entries.size())) {
                    PatchLog.warn("未知包 ID=" + id + " (entries=" + entries.size()
                            + ") 已被跳过,如为网易魔改包，请对照包格式表");
                }
                throw new DecoderException("Packet id out of range: " + id);
            }
            entry = entries.get(id);
            Object type = accessor(entry, McMapper.get("method_entry_type"));
            typeName = String.valueOf(type);
            // v1.2.9.9: 网易地图包整包丢弃。vanilla 解码器有时能解过去但对象是错的，
            // 到 handle 就 Network Protocol Error，连栈都不留。
            if (typeName.indexOf("map_item_data") >= 0) {
                dumpEcMap(buf, id);
                PatchCore.onPacketDropped();
                buf.skipBytes(buf.readableBytes());
                return makeNoopPacket(type);
            }
            // v1.0.8.4: 包过滤规则引擎,isDropType 三布尔 + id==76 特判全部收进规则集（v1.1.1.6: 71→76）
            // v1.0.8.6: 决策经 StrategyGateway 转发,插件可覆盖（返回 DROP 吞包）
            PacketFilterRuleSet rules = currentRules();
            int act = StrategyGateway.active().filterPacket(id, typeName, currentVersion());
            if (act == PatchStrategy.DROP) {
                PatchCore.onPacketDropped();
                rules.logMatch(id, typeName, PacketFilterAction.DROP);
                dumpDrop("rule", id, typeName, buf);
                buf.skipBytes(buf.readableBytes());
                return makeNoopPacket(type);
            }
            Object codec = accessor(entry, McMapper.get("method_entry_codec"));
            if (codec == null) {
                throw new DecoderException("Failed to decode packet '" + typeName + "': no codec");
            }
            net.minecraft.class_2596 decoded = (net.minecraft.class_2596)
                    ((net.minecraft.class_9139) codec).decode(buf);
            PatchCore.onPacketDecoded();
            // v1.1.1.0: 断线定位,记录最后收到的包 ID + 名字
            ExitPacketTracker.onDecoded(id, typeName);
            return decoded;
        } catch (Exception e) {
            // v1.0.8.4: 解码失败兜底,包ID条件规则命中（如 remove_mob_effect 网易 ID=71）则吞包
            if (id >= 0 && StrategyGateway.active().filterPacket(id, null, currentVersion()) == PatchStrategy.DROP) {
                PatchLog.warn("policy: 解码失败按规则吞包 id=" + id + ": " + e);
                dumpDrop("policy", id, typeName, buf);
                buf.skipBytes(buf.readableBytes());
                PatchCore.onPacketDropped();
                if (entry != null) {
                    return makeNoopPacket(accessor(entry, McMapper.get("method_entry_type")));
                }
                return null;
            }
            // v1.2.9.9: 网易负 id 地图包按类型兜底，任何异常都吞
            if (typeName != null && typeName.indexOf("map_item_data") >= 0) {
                dumpEcMap(buf, id);
                PatchLog.warn("decode failed (map), swallowing: " + e);
                buf.skipBytes(buf.readableBytes());
                PatchCore.onPacketDropped();
                if (entry != null) {
                    return makeNoopPacket(accessor(entry, McMapper.get("method_entry_type")));
                }
                return null;
            }
            // v1.0.9.5: 短包类解码失败（网易魔改短结构/Via 转换残缺）→ 吞包保连接
            if (isShortPacketError(e)) {
                PatchLog.warn("decode failed (short packet), swallowing: " + e);
                dumpDrop("short", id, typeName, buf);
                buf.skipBytes(buf.readableBytes());
                PatchCore.onPacketDropped();
                if (entry != null) {
                    return makeNoopPacket(accessor(entry, McMapper.get("method_entry_type")));
                }
                return null;
            }
            // v1.1.6.8: 字段错位型失败（跨版本包体与解码器字段表不符）→ 只吞这一个包保连接。
            // 形态：Not enough bytes in buffer, expected 154, but got 2
            //        Non [a-z0-9/._-] character in path of location: minecraft:#AAAAAA
            if (isMalformedFieldError(e)) {
                PatchLog.warn("decode failed (malformed field), swallowing: " + e);
                dumpDrop("malformed", id, typeName, buf);
                buf.skipBytes(buf.readableBytes());
                PatchCore.onPacketDropped();
                if (entry != null) {
                    return makeNoopPacket(accessor(entry, McMapper.get("method_entry_type")));
                }
                return null;
            }
            // v1.1.1.0: 断线定位,重抛/包装前记录失败包 ID + 名字 + 异常
            ExitPacketTracker.onDecodeFailed(id, typeName, e);
            if (isDecodingException(e)) {
                throw e;
            }
            throw new DecoderException("Failed to decode packet '"
                    + String.valueOf(entry != null ? accessor(entry, McMapper.get("method_entry_type")) : "?") + "'", e);
        }
    }

    private static final String CH_UPLINK = "moduiclient:data";

    // B 端 -> A 的 modui 上行：只认通道名，不认包 ID（B 的 ID 表与 A 不同）。
    // 结构就是 varint ID + varint 通道名长度 + 通道名 + 剩余字节，全程 getByte 不动读指针。
    static byte[] parseUplink(ByteBuf buf) {
        try {
            int start = buf.readerIndex();
            int end = buf.writerIndex();
            int i = start;
            int b;
            int shift = 0;
            while (true) {
                if (i >= end || shift > 35) return null;
                b = buf.getByte(i++) & 0xFF;
                if ((b & 0x80) == 0) break;
                shift += 7;
            }
            int len = 0;
            shift = 0;
            while (true) {
                if (i >= end || shift > 21) return null;
                b = buf.getByte(i++) & 0xFF;
                len |= (b & 0x7F) << shift;
                shift += 7;
                if ((b & 0x80) == 0) break;
            }
            if (len <= 0 || len > 64 || i + len > end) return null;
            StringBuilder sb = new StringBuilder(len);
            for (int k = 0; k < len; k++) sb.append((char) (buf.getByte(i + k) & 0xFF));
            if (!CH_UPLINK.equals(sb.toString())) return null;
            i += len;
            byte[] data = new byte[end - i];
            buf.getBytes(i, data);
            return data;
        } catch (Throwable t) {
            PatchLog.warn("modui uplink parse failed: " + t);
            return null;
        }
    }

    // A<->S 那条 channel 上 D 挂了 proxy_relay_*，用它把真服务器来的下行包排除掉；
    // B 的 channel 没这个 handler，只有 B 的上行才会被截。判不出来就当服务器通道，宁可放过不误吞。
    private static boolean isServerChannel(Object ctxObj) {
        try {
            io.netty.channel.ChannelHandlerContext ctx = (io.netty.channel.ChannelHandlerContext) ctxObj;
            for (String n : ctx.pipeline().names()) {
                if (n != null && n.startsWith("proxy_relay_")) return true;
            }
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean tryCaptureUplink(Object ctxObj, ByteBuf buf) {
        if (isServerChannel(ctxObj)) return false;
        byte[] data = parseUplink(buf);
        if (data == null) return false;
        // D 在字节层已经把原始负载甩给 S 了，这里只管吞，别再发一份，否则 S 收两份
        if (ModUiUplink.isNativeForward()) {
            ModUiUplink.noteSwallowed();
            PatchLog.info("modui uplink: D 已转发，jar 只吞 " + data.length + " 字节");
            return true;
        }
        ModUiUplink.send(data);
        PatchLog.info("modui uplink: 截下 " + data.length + " 字节 -> moduiclient:data");
        return true;
    }

    public static void decodeOuter(Object self, Object ctxObj, Object bufObj, Object outObj) throws Exception {
        initOnce();
        ByteBuf buf = (ByteBuf) bufObj;
        try {
            int save = buf.readerIndex();
            int id = -1;
            try {
                id = net.minecraft.class_8703.method_53016(buf);
            } catch (Throwable ignored) {
                // 预期：包可能不完整/非标准起始，预测 ID 失败属正常，由下方正式 decode 决定处置
            }
            buf.readerIndex(save);
            // v1.3.5.3: B 端 modui 点击从私有通道 twinproxy:modui 上来，
            // 在字节层截下换官方通道真发进 S，不下发也不进管道
            if (tryCaptureUplink(ctxObj, buf)) {
                buf.skipBytes(buf.readableBytes());
                PatchCore.onPacketDropped();
                return;
            }
            net.minecraft.class_2596 packet;
            try {
                Field f = self.getClass().getDeclaredField(McMapper.get("field_packet_table"));
                f.setAccessible(true);
                Object table = f.get(self);
                Object codec = table.getClass().getMethod(McMapper.get("method_table_codec")).invoke(table);
                packet = (net.minecraft.class_2596) ((net.minecraft.class_9139) codec).decode(buf);
            } catch (Exception e) {
                // v1.0.8.4: 解码失败兜底,包ID条件规则命中（如 remove_mob_effect 网易 ID=71）则吞包
                if (id >= 0 && StrategyGateway.active().filterPacket(id, null, currentVersion()) == PatchStrategy.DROP) {
                    PatchLog.warn("policy: 解码失败按规则吞包 id=" + id + " (outer): " + e);
                    dumpDrop("policy-outer", id, null, buf);
                    buf.skipBytes(buf.readableBytes());
                    PatchCore.onPacketDropped();
                    return;
                }
                // v1.0.9.5: 短包类解码失败 → 吞包保连接（outer 层）
                if (isShortPacketError(e)) {
                    PatchLog.warn("decode failed (short packet), swallowing (outer): " + e);
                    dumpDrop("short-outer", id, null, buf);
                    buf.skipBytes(buf.readableBytes());
                    PatchCore.onPacketDropped();
                    return;
                }
                // v1.1.6.8: 字段错位型失败 → 吞包保连接（outer 层）
                if (isMalformedFieldError(e)) {
                    PatchLog.warn("decode failed (malformed field), swallowing (outer): " + e);
                    dumpDrop("malformed-outer", id, null, buf);
                    buf.skipBytes(buf.readableBytes());
                    PatchCore.onPacketDropped();
                    return;
                }
                if (e instanceof net.minecraft.class_10942) {
                    dumpDrop("incomplete", id, null, buf);
                    buf.skipBytes(buf.readableBytes());
                }
                // v1.1.1.0: 断线定位,外层 decode 失败重抛前记录（type 未知仅 ID，内层会补 type）
                ExitPacketTracker.onDecodeFailed(id, null, e);
                throw e;
            }
            if (packet == null) {
                // v1.1.2.0: 内层 Hook.decode 判定该包在 A 端 1.21.8 无对应（跨版本 DROP），
                // 已自行消费缓冲区,这里直接丢弃，不下发也不送入 netty 管道，避免 null 触发 NPE
                buf.skipBytes(buf.readableBytes());
                PatchCore.onPacketDropped();
                return;
            }
            int extra = buf.readableBytes();
            if (extra > 0) {
                buf.skipBytes(extra);
            }
            @SuppressWarnings("unchecked")
            List<Object> out = (List<Object>) outObj;
            out.add(packet);
            // v1.1.1.0: 断线定位兜底,内层 decode 未走到时也用包对象补记最后包（ID + PacketType 名）
            try {
                ExitPacketTracker.onDecoded(id, String.valueOf(packet.method_65080()));
            } catch (Throwable ignored) {
            }
            net.minecraft.class_8700.method_56347((ChannelHandlerContext) ctxObj, packet);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static void handleRegistryData(Object self, Object packet) {
        initOnce();
        net.minecraft.class_8734 pkt = (net.minecraft.class_8734) packet;
        try {
            dumpRegistryIfItem(pkt);
        } catch (Throwable ignored) {
        }
        if (PatchCore.isSinglePlayer()) {
            net.minecraft.class_2600.method_11074(pkt, (net.minecraft.class_8732) (Object) self,
                    net.minecraft.class_310.method_1551().method_74186());
            registryField(self).method_56583(pkt.comp_2258(), pkt.comp_2259());
            return;
        }
        if (StrategyGateway.active().shouldSkipRegistry()) {
            try {
                net.minecraft.class_2600.method_11074(pkt, (net.minecraft.class_8732) (Object) self,
                        net.minecraft.class_310.method_1551().method_74186());
                registryField(self).method_56583(pkt.comp_2258(), pkt.comp_2259());
                PatchCore.onConnected();
                PatchCore.onRegistryOk(String.valueOf(pkt.comp_2258()));
            } catch (Throwable t) {
                PatchCore.onRegistrySkip(String.valueOf(pkt.comp_2258()), t);
            }
        } else {
            net.minecraft.class_2600.method_11074(pkt, (net.minecraft.class_8732) (Object) self,
                    net.minecraft.class_310.method_1551().method_74186());
            registryField(self).method_56583(pkt.comp_2258(), pkt.comp_2259());
        }
    }

    /** 把 A 端物品注册表按 id 顺序导出，B 端靠它做 id 映射，解决自定义物品紫黑 */
    private static void dumpRegistryIfItem(net.minecraft.class_8734 pkt) {
        String key = String.valueOf(pkt.comp_2258());
        if (!key.contains("item")) return;
        java.util.List<?> list = pkt.comp_2259();
        StringBuilder sb = new StringBuilder("# A 端物品注册表，行号即网络 id\r\n");
        for (int i = 0; i < list.size(); i++) {
            Object e = list.get(i);
            String nm = String.valueOf(e);
            try {
                nm = String.valueOf(e.getClass().getMethod("comp_2256").invoke(e));
            } catch (Throwable ignored) {
            }
            sb.append(i).append('\t').append(nm).append("\r\n");
        }
        try {
            java.nio.file.Path out = java.nio.file.Paths.get(
                    System.getProperty("user.dir"), "TwinProxy_item_registry_A.tsv");
            java.nio.file.Files.write(out, sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            PatchLog.info("物品表已导出 -> " + out + "，共 " + list.size() + " 条");
        } catch (Throwable t) {
            PatchLog.warn("物品表导出失败: " + t);
        }
    }

    public static void handleUpdateTags(Object self, Object packet) {
        initOnce();
        net.minecraft.class_2790 pkt = (net.minecraft.class_2790) packet;
        if (PatchCore.isSinglePlayer()) {
            net.minecraft.class_2600.method_11074(pkt, (net.minecraft.class_8705) (Object) self,
                    net.minecraft.class_310.method_1551().method_74186());
            registryField(self).method_56586(pkt.method_12000());
            return;
        }
        if (StrategyGateway.active().shouldSkipTags()) {
            try {
                net.minecraft.class_2600.method_11074(pkt, (net.minecraft.class_8705) (Object) self,
                        net.minecraft.class_310.method_1551().method_74186());
                registryField(self).method_56586(pkt.method_12000());
                PatchCore.onConnected();
                PatchCore.onTagsOk();
            } catch (Throwable t) {
                PatchCore.onTagSkip(t);
            }
        } else {
            net.minecraft.class_2600.method_11074(pkt, (net.minecraft.class_8705) (Object) self,
                    net.minecraft.class_310.method_1551().method_74186());
            registryField(self).method_56586(pkt.method_12000());
        }
    }

    public static void onDisconnectedInit(Object self) {
        initOnce();
        try {
            net.minecraft.class_419 screen = (net.minecraft.class_419) self;
            net.minecraft.class_2561 title = null;
            net.minecraft.class_2561 reason = null;
            try {
                Field f = net.minecraft.class_437.class.getDeclaredField("field_22785");
                f.setAccessible(true);
                title = (net.minecraft.class_2561) f.get(screen);
            } catch (Throwable t) {
                // 断线低频路径,映射字段缺失说明 MC 版本/混淆名变化，需更新源码
                PatchLog.warn("读取断线标题字段失败（MC 映射可能变化）: " + t);
            }
            try {
                Field f = net.minecraft.class_419.class.getDeclaredField("field_44551");
                f.setAccessible(true);
                reason = (net.minecraft.class_2561) f.get(screen);
            } catch (Throwable t) {
                PatchLog.warn("读取断线原因字段失败（MC 映射可能变化）: " + t);
            }
            PatchCore.onDisconnected(screen, title, reason);
            // v1.0.8.6: 踢人翻译决策经策略网关（插件可覆盖翻译表）
            if (StrategyGateway.active().shouldTranslateKick() && reason != null) {
                String zh = StrategyGateway.active().translateKick(reason.getString());
                if (zh != null && !zh.equals(reason.getString())) {
                    PatchCore.replaceScreenText(screen, zh);
                }
            }
        } catch (Throwable t) {
            PatchLog.warn("onDisconnectedInit failed: " + t);
        }
    }

    // v1.2.8.9: 原来写死 field_48766，版本一变就炸。改成按字段类型在类树里找，找到就缓存
    private static volatile Field registryFld;

    private static net.minecraft.class_9173 registryField(Object self) {
        try {
            Field f = registryFld;
            if (f == null || !f.getDeclaringClass().isInstance(self)) {
                synchronized (Hook.class) {
                    f = registryFld;
                    if (f == null || !f.getDeclaringClass().isInstance(self)) {
                        f = findRegistryField(self.getClass());
                        registryFld = f;
                    }
                }
            }
            return (net.minecraft.class_9173) f.get(self);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static Field findRegistryField(Class<?> start) throws NoSuchFieldException {
        for (Class<?> c = start; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType() == net.minecraft.class_9173.class) {
                    f.setAccessible(true);
                    return f;
                }
            }
        }
        // 兜底：老名字
        Field f = start.getDeclaredField("field_48766");
        f.setAccessible(true);
        return f;
    }

    /** v1.0.8.4: 当前规则集（策略开关关闭时返回空规则集 = 全部透传） */
    private static PacketFilterRuleSet currentRules() {
        PatchConfig c = PatchConfig.CURRENT;
        if (c == null || c.policy == null || !c.policy.enabled) {
            return EMPTY_RULES;
        }
        return PacketFilterRuleSet.safe(c.policy.rules);
    }

    /* v1.0.8.5: Vape MinecraftVersionConstraint 借鉴,当前 MC 版本（用于规则 minVersion/maxVersion 过滤）。 */
    private static volatile String cachedVersion;

    public static String currentVersion() {
        String v = cachedVersion;
        if (v != null) {
            return v;
        }
        v = "";
        try {
            Object loader = Class.forName("net.fabricmc.loader.api.FabricLoader")
                    .getMethod("getInstance").invoke(null);
            if (loader != null) {
                Object gv = loader.getClass().getMethod("getGameVersion").invoke(loader);
                if (gv != null) {
                    v = String.valueOf(gv);
                }
            }
        } catch (Throwable ignored) {
            // 非 Fabric 环境（Agent 注入）→ 用配置覆盖
        }
        if (v.isEmpty()) {
            PatchConfig c = PatchConfig.CURRENT;
            if (c != null && c.policy != null && c.policy.targetVersion != null
                    && !c.policy.targetVersion.trim().isEmpty()) {
                v = c.policy.targetVersion.trim();
            }
        }
        cachedVersion = v;
        return v;
    }

    private static final PacketFilterRuleSet EMPTY_RULES = new PacketFilterRuleSet();

    private static Object accessor(Object entry, String name) {
        try {
            return entry.getClass().getMethod(name).invoke(entry);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isDecodingException(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            String n = cur.getClass().getName();
            if (n != null && n.endsWith(DECODE_EXC_SUFFIX)) {
                return true;
            }
        }
        return false;
    }

    /** v1.1.6.8: 字段错位型异常识别,包体字段与解码器声明不符（长度错读 / 资源名读进文本） */
    private static boolean isMalformedFieldError(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            String m = cur.getMessage();
            if (m == null) continue;
            if (m.contains("Not enough bytes in buffer")
                    || m.contains("character in path of location")
                    || m.contains("Non [a-z0-9/._-]")
                    // v1.1.7.1: set_entity_data 的 serializer id 读到垃圾值（33554431）
                    // 1.21.11 在 EntityDataSerializers 里抛 "Unknown serializer type"
                    // 这类包已无法还原，整包丢弃（丢一次实体外观，不影响连接）
                    || m.contains("Unknown serializer type")
                    // v1.2.9.9: ByteArray 长度读到超过剩余字节
                    || m.contains("is bigger than allowed")) {
                return true;
            }
        }
        return false;
    }

    /** v1.0.9.5: 短包类异常识别（IndexOutOfBounds 或"字段长度超过可读字节"） */
    private static boolean isShortPacketError(Throwable t) {
        for (Throwable cur = t; cur != null; cur = cur.getCause()) {
            if (cur instanceof IndexOutOfBoundsException) {
                return true;
            }
            // v1.2.9.8: 长度字段读成垃圾（NBT byte array 长度为负）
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

    private static net.minecraft.class_2596 makeNoopPacket(Object type) {
        final net.minecraft.class_9145 t = (net.minecraft.class_9145) type;
        return new net.minecraft.class_2596() {
            @Override
            public net.minecraft.class_9145 method_65080() {
                return t;
            }

            @Override
            public void method_65081(net.minecraft.class_2547 handler) {
            }
        };
    }
}

// ==================== [merged] TwinProxyViaGuard.java ====================
/* Via 前守卫,在 ViaFabricPlus 解码器之前拦截网易魔改/转换残缺包。 */
@Sharable
final class TwinProxyViaGuard extends ChannelInboundHandlerAdapter {

    /** 服务器协议(clientbound)包 ID */
    private static final int ID_SET_BORDER_LERP_SIZE = 0x57;
    private static final int ID_SET_EQUIPMENT = 0x64;
    private static final int ID_PLAYER_CHAT = 0x3F;

    /** v1.2.4.2 诊断：守卫实际收到多少包、多少是 ByteBuf、多少 >3000 字节 */
    private static final java.util.concurrent.atomic.AtomicLong gPkt =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong gBig =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong gNonBuf =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile boolean moveFailLogged = false;

    /** 探测 Via 解码器的类名特征（覆盖 ViaDecodeHandler / ViaFabricPlusDecoder） */
    private static final String VIA_HANDLER_HINT = "ViaDecodeHandler";
    private static final String VIA_DECODER_HINT = "ViaFabricPlusDecoder";

    private volatile boolean moved = false;
    /** 前移成功后 Via 解码器的管道名（供移动成功的当前包续广播） */
    private volatile String viaNameCache = null;

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
        tryMove(ctx);
    }

    /** 探测 Via 解码器并把自己前移到其前面；成功返回 true（此时当前 ctx 已随 remove 失效）。 */
    private boolean tryMove(ChannelHandlerContext ctx) {
        if (moved) {
            return false;
        }
        try {
            ChannelPipeline p = ctx.pipeline();
            String viaName = null;
            for (Map.Entry<String, io.netty.channel.ChannelHandler> e : p.toMap().entrySet()) {
                // 纯类名探测（零编译期依赖，兼容 ViaDecodeHandler / ViaFabricPlusDecoder 各实现）
                String n = e.getValue().getClass().getName();
                if (n.contains(VIA_HANDLER_HINT) || n.contains(VIA_DECODER_HINT)) {
                    viaName = e.getKey();
                    break;
                }
            }
            if (viaName != null) {
                String self = ctx.name();
                if (self != null && !self.equals(viaName)) {
                    // v1.0.9.8: 先按名移除链尾旧位置，再同名重新挂到 Via 前。
                    // 直接 addBefore(this) 会因 checkMultiplicity（非 @Sharable）+ 重名
                    // 双异常必失败，导致守卫永远留在链尾（v1.0.9.7 Bug B 修复实际无效）。
                    p.remove(self);
                    p.addBefore(viaName, self, this);
                    viaNameCache = viaName;
                    moved = true;
                    return true;
                }
            }
        } catch (Throwable t) {
            // 前移失败（如 Via 恰好此刻被移除/重注入）,保持未移动，下一包再试
        }
        return false;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        // 兜底探测：handlerAdded 早于 Via 注入时，首个包到达时 Via 一定已就位
        if (tryMove(ctx)) {
            // v1.0.9.8: 移动成功,当前 ctx 已随 remove 失效，把当前包从 Via 处继续
            // 广播（不丢包；守卫从下一包开始生效）
            String v = viaNameCache;
            io.netty.channel.ChannelHandlerContext viaCtx = v != null ? ctx.pipeline().context(v) : null;
            if (viaCtx != null) {
                viaCtx.fireChannelRead(msg);
            } else {
                ctx.fireChannelRead(msg);
            }
            return;
        }
        if (!moveFailLogged) {
            moveFailLogged = true;
            try {
                com.twinproxypatch.PatchLog.warn("via-guard: 仍未找到 Via 解码器，所在链条="
                        + ctx.pipeline().names());
            } catch (Throwable ignore) {
            }
        }
        if (!(msg instanceof ByteBuf)) {
            gNonBuf.incrementAndGet();
            long nn = gPkt.incrementAndGet();
            if (nn % 200 == 0) {
                com.twinproxypatch.PatchLog.info("via-guard: pkt=" + nn + " big=" + gBig.get()
                        + " nonBuf=" + gNonBuf.get() + " moved=" + moved);
            }
            ctx.fireChannelRead(msg);
            return;
        }
        ByteBuf buf = (ByteBuf) msg;
        int ridx = buf.readerIndex();
        try {
            int id = readVarInt(buf);
            // v1.2.4.0: chunk 走 Via 之前先把自定义 state id 换成等长原版占位。
            // 不做这步，ViaFabricPlus 的 1.21.8→1.21.11 映射表查不到 27946..30130，
            // 会降级成原版/air，客户端那边 byId 钩子再无从还原（世界大片空白）。
            if (buf.readableBytes() > 3000) {
                gBig.incrementAndGet();
                int bodyStart = buf.readerIndex();
                int blen = buf.readableBytes();
                byte[] body = new byte[blen];
                buf.getBytes(bodyStart, body);
                try {
                    // v1.2.4.1: 直接引用（编译期符号，ProGuard 改名会同步）。
                    // v1.2.4.0 用反射 Class.forName 找类，混淆后类名被改，永远拿不到 → 桥一次都没跑。
                    if (com.twinproxypatch.patch.ChunkIdRemap.viaPre(body)) {
                        buf.setBytes(bodyStart, body);
                    }
                } catch (Throwable t) {
                    // 桥失败,原样放行，绝不阻断连接
                }
                buf.readerIndex(ridx);
                ctx.fireChannelRead(msg);
                return;
            }
            if (id == ID_SET_BORDER_LERP_SIZE) {
                com.twinproxypatch.PatchLog.info("via-guard: drop SET_BORDER_LERP_SIZE(0x57)");
                Hook.dumpDrop("via-guard", id, "set_border_lerp_size", buf);
                buf.skipBytes(buf.readableBytes());
                ReferenceCountUtil.release(msg);
                return;
            }
            if (id == ID_SET_EQUIPMENT) {
                if (repairSetEquipment(buf)) {
                    // 已修复（或包本身完整）,复位到包起始，让 Via 从头解析（含补的 item）
                    buf.readerIndex(ridx);
                    ctx.fireChannelRead(msg);
                    return;
                }
                // 结构异常修复失败 → 复位并放行（交给 Via 原逻辑）
                buf.readerIndex(ridx);
                ctx.fireChannelRead(msg);
                return;
            }
            // PLAYER_CHAT 及其余：放行
        } catch (Throwable t) {
            // 读失败（压缩帧/非标准起始）→ 放行不误伤
        }
        buf.readerIndex(ridx);
        ctx.fireChannelRead(msg);
    }

    /* SET_EQUIPMENT 修复：读 entity VarInt + slot byte 后，若 item 数据缺失 */
    private static boolean repairSetEquipment(ByteBuf buf) {
        int start = buf.readerIndex();
        try {
            readVarInt(buf);        // entityId
            buf.readByte();         // slot
            if (buf.readableBytes() == 0) {
                buf.ensureWritable(1);
                buf.writeByte(0x00); // present=false（空 item）
                com.twinproxypatch.PatchLog.info("via-guard: repaired SET_EQUIPMENT(0x64) +empty item");
                return true;
            }
            return true; // item 数据已存在,放行（若 Via 仍炸由 ignore 兜底）
        } catch (Throwable t) {
            buf.readerIndex(start);
            return false;
        }
    }

    private static int readVarInt(ByteBuf buf) {
        int val = 0;
        int shift = 0;
        while (shift < 32) {
            byte b = buf.readByte();
            val |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return val;
            }
            shift += 7;
        }
        throw new RuntimeException("VarInt too big");
    }
}
