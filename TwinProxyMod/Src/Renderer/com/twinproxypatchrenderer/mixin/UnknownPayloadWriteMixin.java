package com.twinproxypatchrenderer.mixin;

import com.twinproxypatchrenderer.modui.ModUiClick;
import net.minecraft.class_2540;
import net.minecraft.class_8711;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 1.21.11 发 custom_payload 时，未在编译期注册表里的通道会走 class_8711（只存 Identifier），
 * 它的写入方法是空实现，导致包发出去只有通道名、没有数据。
 * 这里在它唯一的写出口补字节，就能带数据发出去，不用注册 payload 类型。
 */
@Mixin(class_8711.class)
public abstract class UnknownPayloadWriteMixin {

    @Inject(method = "method_56493(Lnet/minecraft/class_8711;Lnet/minecraft/class_2540;)V", at = @At("RETURN"))
    private static void tpFillData(class_8711 payload, class_2540 buf, CallbackInfo ci) {
        ModUiClick.fill(payload.comp_1678(), buf);
    }
}
