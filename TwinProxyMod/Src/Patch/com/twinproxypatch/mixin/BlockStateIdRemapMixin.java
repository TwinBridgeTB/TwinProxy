package com.twinproxypatch.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/* 自定义方块 → 泥土占位（在方块状态表的 byId 这一层拦）。 */
@Mixin(net.minecraft.class_2361.class)
public abstract class BlockStateIdRemapMixin<T> {

    private static final java.util.concurrent.atomic.AtomicInteger probe =
            new java.util.concurrent.atomic.AtomicInteger();

    private static final java.util.concurrent.atomic.AtomicInteger realHits =
            new java.util.concurrent.atomic.AtomicInteger();

    @Inject(method = "method_10200", at = @At("HEAD"), cancellable = true)
    private void twinproxy_dirtPlaceholder(int id, CallbackInfoReturnable<T> cir) {
        try {
            if (!com.twinproxypatch.patch.BlockStateFallback.inRange(id))
                return;
            Object self = this;
            boolean isBlockStates = self == com.twinproxypatch.patch.BlockStateFallback.blockStateIds();
            if (!isBlockStates) {
                // 探针：区间内 id 被别的 IdMap 查了 → 说明 chunk 解析走的不是方块状态表
                if (probe.incrementAndGet() <= 8) {
                    com.twinproxypatch.PatchLog.warn("[probe] in-range id " + id
                            + " 由非方块状态表解析: " + self.getClass().getName());
                }
                return;
            }
            if (probe.incrementAndGet() <= 8) {
                com.twinproxypatch.PatchLog.info("[probe] 方块状态表命中 id " + id + "（将替换）");
            }
            // v1.2.0.10: 先看这个 id 有没有在 B 端注册成真方块（带 A 端原模型/贴图）。
            // 注册成功就直接给真方块，只有注册不到的才退回泥土。
            Object real = com.twinproxypatch.patch.BlockRegistrar.stateFor(id);
            if (real != null) {
                if (realHits.incrementAndGet() <= 8) {
                    com.twinproxypatch.PatchLog.info("[blockreg] 自定义方块 id " + id + " → 已注册方块");
                }
                cir.setReturnValue((T) real);
                return;
            }
            Object dirt = com.twinproxypatch.patch.BlockStateFallback.dirtState();
            if (dirt == null)
                return;                                   // 找不到泥土就放行原逻辑
            com.twinproxypatch.patch.BlockStateFallback.onReplaced(id);
            cir.setReturnValue((T) dirt);
        } catch (Throwable ignored) {
            // 占位路径自身出错不能影响原解码
        }
    }
}
