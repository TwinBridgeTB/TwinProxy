package com.twinproxypatch.mixin;

import net.minecraft.class_2561;
import net.minecraft.class_419;
import net.minecraft.class_437;
import net.minecraft.class_9812;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/* 断线界面（DisconnectedScreen）钩子： */
@Mixin(net.minecraft.class_419.class)
public abstract class DisconnectedScreenMixin {

    @Inject(method = "<init>(Lnet/minecraft/class_437;Lnet/minecraft/class_2561;Lnet/minecraft/class_2561;)V",
            at = @At("RETURN"))
    private void twinproxypatch$onInit3(net.minecraft.class_437 parent,
                                        net.minecraft.class_2561 title,
                                        net.minecraft.class_2561 reason,
                                        CallbackInfo ci) {
        handle(title, reason);
    }

    @Inject(method = "<init>(Lnet/minecraft/class_437;Lnet/minecraft/class_2561;Lnet/minecraft/class_2561;Lnet/minecraft/class_2561;)V",
            at = @At("RETURN"))
    private void twinproxypatch$onInit4(net.minecraft.class_437 parent,
                                        net.minecraft.class_2561 title,
                                        net.minecraft.class_2561 reason,
                                        net.minecraft.class_2561 detail,
                                        CallbackInfo ci) {
        handle(title, reason);
    }

    @Inject(method = "<init>(Lnet/minecraft/class_437;Lnet/minecraft/class_2561;Lnet/minecraft/class_9812;)V",
            at = @At("RETURN"))
    private void twinproxypatch$onInitDetails(net.minecraft.class_437 parent,
                                              net.minecraft.class_2561 title,
                                              net.minecraft.class_9812 details,
                                              CallbackInfo ci) {
        handle(title, details.comp_2853());
    }

    @Inject(method = "<init>(Lnet/minecraft/class_437;Lnet/minecraft/class_2561;Lnet/minecraft/class_9812;Lnet/minecraft/class_2561;)V",
            at = @At("RETURN"))
    private void twinproxypatch$onInitDetails4(net.minecraft.class_437 parent,
                                               net.minecraft.class_2561 title,
                                               net.minecraft.class_9812 details,
                                               net.minecraft.class_2561 extra,
                                               CallbackInfo ci) {
        handle(title, details.comp_2853());
    }

    private void handle(net.minecraft.class_2561 title, net.minecraft.class_2561 reason) {
        net.minecraft.class_419 screen = (net.minecraft.class_419) (Object) this;
        com.twinproxypatch.PatchCore.onDisconnected(screen, title, reason);
        if (com.twinproxypatch.PatchCore.shouldTranslateKick() && reason != null) {
            String zh = com.twinproxypatch.Translation.translateKick(reason.getString());
            if (zh != null && !zh.equals(reason.getString())) {
                com.twinproxypatch.PatchCore.replaceScreenText(screen, zh);
            }
        }
    }
}
