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
