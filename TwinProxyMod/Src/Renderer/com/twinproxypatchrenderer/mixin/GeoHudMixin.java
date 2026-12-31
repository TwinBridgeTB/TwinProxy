package com.twinproxypatchrenderer.mixin;

import com.twinproxypatchrenderer.GeoAdjust;
import com.twinproxypatchrenderer.GeoHud;
import com.twinproxypatchrenderer.GeoKeys;
import com.twinproxypatchrenderer.GeoSnap;
import com.twinproxypatchrenderer.modui.ModUiHud;
import net.minecraft.class_329;
import net.minecraft.class_332;
import net.minecraft.class_9779;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// HUD 主渲染末尾挂自己的面板
@Mixin(class_329.class)
public abstract class GeoHudMixin {

    @Inject(method = "method_1753", at = @At("TAIL"))
    private void tpHud(class_332 ctx, class_9779 tick, CallbackInfo ci) {
        GeoAdjust.poll();
        GeoKeys.poll();
        GeoSnap.tick();
        GeoHud.draw(ctx);
        ModUiHud.get().draw(ctx);
    }
}
