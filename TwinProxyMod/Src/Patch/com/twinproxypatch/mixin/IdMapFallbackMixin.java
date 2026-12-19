package com.twinproxypatch.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/* v1.1.7.1 兜底一：注册表 id 越界不再抛异常。 */
@Mixin(net.minecraft.class_2359.class)
public interface IdMapFallbackMixin<T> {

    @Inject(method = "method_39974", at = @At("HEAD"), cancellable = true)
    private void twinproxy_idFallback(int id, CallbackInfoReturnable<T> cir) {
        try {
            net.minecraft.class_2359<T> self = (net.minecraft.class_2359<T>) (Object) this;
            if (self.method_10200(id) == null) {
                T fallback = self.method_10200(0);
                if (fallback != null) {
                    com.twinproxypatch.PatchLog.warn("[idmap] id " + id + " out of range (size="
                            + self.method_10204() + "), fallback to 0");
                    cir.setReturnValue(fallback);
                }
            }
        } catch (Throwable ignored) {
            // 兜底路径自身出错就放行原逻辑
        }
    }
}
