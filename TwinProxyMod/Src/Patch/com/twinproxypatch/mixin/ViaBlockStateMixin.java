package com.twinproxypatch.mixin;

import com.twinproxypatch.PatchLog;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.atomic.AtomicLong;

/* 让 ViaFabricPlus 跳过自定义方块状态。 */
@Mixin(targets = "com.viaversion.viaversion.api.data.MappingDataBase")
public class ViaBlockStateMixin {

    private static final int TWIN_MIN = 27946;
    private static final int TWIN_MAX = 30130;

    private static final AtomicLong PASSED = new AtomicLong();

    @Inject(method = "getNewBlockStateId", at = @At("HEAD"), cancellable = true)
    private void twinproxy$keepCustomState(int id, CallbackInfoReturnable<Integer> cir) {
        if (id >= TWIN_MIN && id <= TWIN_MAX) {
            long n = PASSED.incrementAndGet();
            if (n == 1 || n % 20000 == 0) {
                PatchLog.info("via-mix: 透传自定义 state id=" + id + "（累计 " + n + " 次）");
            }
            cir.setReturnValue(id);
        }
    }
}
