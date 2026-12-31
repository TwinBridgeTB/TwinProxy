package com.twinproxypatchrenderer.mixin;

import com.twinproxypatchrenderer.blockgeo.BlockGeoSwap;

import net.minecraft.class_1087;
import net.minecraft.class_2680;
import net.minecraft.class_773;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 方块模型分发：自定义方块换成 A 端真几何
@Mixin(class_773.class)
public abstract class BlockModelShaperMixin {

    @Inject(method = "method_3335", at = @At("RETURN"), cancellable = true)
    private void tpGeoBlockModel(class_2680 state, CallbackInfoReturnable<class_1087> cir) {
        class_1087 v = cir.getReturnValue();
        if (v == null)
            return;
        class_1087 r = BlockGeoSwap.wrap(state, v);
        if (r != null)
            cir.setReturnValue(r);
    }
}
