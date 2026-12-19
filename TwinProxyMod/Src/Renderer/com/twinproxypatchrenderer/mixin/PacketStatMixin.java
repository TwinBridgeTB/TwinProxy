package com.twinproxypatchrenderer.mixin;

import com.twinproxypatchrenderer.GeoStat;
import io.netty.buffer.ByteBuf;
import net.minecraft.class_9136;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 下行包计数：只看长度，不碰内容，Patch 的解包逻辑不受影响
@Mixin(class_9136.class)
public abstract class PacketStatMixin {

    @Inject(method = "method_56425", at = @At("HEAD"))
    private void tpCount(ByteBuf buf, CallbackInfoReturnable<Object> cir) {
        try {
            GeoStat.packet(buf.readableBytes());
        } catch (Throwable ignored) {
        }
    }
}
