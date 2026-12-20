package com.twinproxypatch.mixin;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import java.util.List;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/* 原版解码外层（class_2543.decode）剩余字节容忍。 */
@Mixin(net.minecraft.class_2543.class)
public abstract class PacketDecoderOuterMixin {

    /** 原解码表：private final class_9127<T> field_48536（@Shadow 映射） */
    @Shadow @Final
    private net.minecraft.class_9127 field_48536;

    @Overwrite
    protected void decode(ChannelHandlerContext ctx, ByteBuf buf, List<Object> out) throws Exception {
        // v1.9.0: 先读包 ID（VarInt），用于识别 remove_mob_effect（v1.1.1.6: B 端 1.21.11 实为 id=76）
        int save = buf.readerIndex();
        int id = -1;
        try {
            id = net.minecraft.class_8703.method_53016(buf);
        } catch (Throwable t) {
            // 预期：包不完整/非标准起始时预测 ID 失败，由下方正式 decode 处置
        }
        buf.readerIndex(save);
        net.minecraft.class_2596 packet;
        try {
            packet = (net.minecraft.class_2596) this.field_48536.comp_2236().decode(buf);
        } catch (Exception e) {
            // v1.1.1.6 起这里用 id == 76 判断 remove_mob_effect，但 76 只在 139 项表下成立，
            // 换表长/换版本就会把别的包当它吞掉。v1.1.8.9 改为看异常信息里的包类型名：
            // 内层抛的是 "Failed to decode packet 'clientbound/minecraft:remove_mob_effect'…"，
            // 名字对得上才吞，对不上就走下面的短包容错/重抛，不被误吞。
            String em = e.getMessage();
            if (em != null && em.contains("remove_mob_effect")) {
                com.twinproxypatch.PatchLog.warn("remove_mob_effect decode failed, swallowing (outer, id="
                        + id + "): " + e);
                buf.skipBytes(buf.readableBytes());
                return;
            }
            // v1.0.9.5: 短包类解码失败（网易魔改短结构/Via 转换残缺）→ 吞包保连接，
            // 连接不断线（原版此处 rethrow 会被 Minecraft 判"此服务器发送了一个无效的数据包"断线）
            if (isShortPacketError(e)) {
                com.twinproxypatch.PatchLog.warn("decode failed (short packet), swallowing (outer): " + e);
                buf.skipBytes(buf.readableBytes());
                return;
            }
            // v1.5.6: 恢复原版 rethrow（v1.5.5"吞一切"会静默丢失出生点/位置等
            // 关键包，导致永远卡在登录）。网易包还原改由 DLL 侧处理。
            if (e instanceof net.minecraft.class_10942) {
                buf.skipBytes(buf.readableBytes());
            }
            // v1.1.1.0: 断线定位,重抛前记录失败包（type 未知仅 ID，内层会补 type）
            com.twinproxypatch.ExitPacketTracker.onDecodeFailed(id, null, e);
            throw e;
        }
        if (packet == null) {
            // v1.1.2.0: 内层判定该包在 A 端 1.21.8 无对应（跨版本 DROP），已自行消费缓冲区,
            // 这里直接丢弃，不 add 也不送管道，避免 null 触发 NPE
            buf.skipBytes(buf.readableBytes());
            return;
        }
        int extra = buf.readableBytes();
        if (extra > 0) {
            // v1.5.4: 网易魔改包体多余字段直接跳过，不抛 IOException，B 端收到包主体
            buf.skipBytes(extra);
        }
        out.add(packet);
        // v1.1.1.0: 断线定位兜底,内层 decode 未走到时也用包对象补记最后包（ID + PacketType 名）
        try {
            com.twinproxypatch.ExitPacketTracker.onDecoded(id, String.valueOf(packet.method_65080()));
        } catch (Throwable ignored) {
        }
        net.minecraft.class_8700.method_56347(ctx, packet);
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
}
