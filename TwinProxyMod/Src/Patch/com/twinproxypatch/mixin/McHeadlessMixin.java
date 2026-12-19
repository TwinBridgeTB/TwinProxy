package com.twinproxypatch.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Main.<clinit> 把 java.awt.headless 写死成 true，改回来才能开 Swing 面板
@Mixin(targets = "net.minecraft.client.main.Main")
public final class McHeadlessMixin {

    @Inject(method = "<clinit>", at = @At("RETURN"), require = 0)
    private static void twinproxy$restoreHeadlessForGui(CallbackInfo ci) {
        try {
            System.setProperty("java.awt.headless", "false");
        } catch (Throwable ignored) {
        }
    }
}