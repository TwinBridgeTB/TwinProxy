package com.twinproxypatch.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/* 频率计数放接口外面，避免静态字段被拷进目标类 */
final class DiagCounter {
    static final java.util.concurrent.atomic.AtomicLong IDMAP_FALLBACK =
            new java.util.concurrent.atomic.AtomicLong();
}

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
                    // 解 chunk 时方块状态 id 越界是常态，逐条打会把世界加载拖死
                    long n = DiagCounter.IDMAP_FALLBACK.incrementAndGet();
                    if (n <= 20 || n % 5000 == 0)
                        com.twinproxypatch.PatchLog.warn("[idmap] id " + id + " out of range (size="
                                + self.method_10204() + "), fallback to 0 n=" + n);
                    cir.setReturnValue(fallback);
                }
            }
        } catch (Throwable ignored) {
            // 兜底路径自身出错就放行原逻辑
        }
    }
}
