package com.twinproxypatchrenderer.mixin;

import com.twinproxypatchrenderer.RLog;
import com.twinproxypatchrenderer.geo.GeoEntityRegistry;
import com.twinproxypatchrenderer.geo.GeoRenderer;
import com.twinproxypatchrenderer.geo.GeoState;
import net.minecraft.class_10042;
import net.minecraft.class_1297;
import net.minecraft.class_898;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 自定义实体走自己的几何渲染器，其它实体原样
@Mixin(class_898.class)
public abstract class GeoEntityDispatchMixin {

    private static final java.util.concurrent.atomic.AtomicBoolean FIRED = new java.util.concurrent.atomic.AtomicBoolean();

    @Inject(method = "method_3953", at = @At("HEAD"), cancellable = true)
    private void tpUseGeoRenderer(class_1297 entity, CallbackInfoReturnable<Object> cir) {
        if (FIRED.compareAndSet(false, true)) {
            RLog.info("geodisp: 拦截生效");
        }
        GeoRenderer renderer = GeoEntityRegistry.lookup(entity, this);
        if (renderer != null) {
            cir.setReturnValue(renderer);
        }
    }

    // 新版按 state 再查一次表，只认自己的 state
    // 注意参数必须是 class_10017：写成 class_10042 签名不匹配，注入会静默失效，
    // 之后原版渲染器接到 GeoState 就 checkcast 崩
    @Inject(method = "method_68832", at = @At("HEAD"), cancellable = true)
    private void tpUseGeoRendererByState(net.minecraft.class_10017 state, CallbackInfoReturnable<Object> cir) {
        if (state instanceof GeoState) {
            GeoState gs = (GeoState) state;
            if (gs.renderer != null) cir.setReturnValue(gs.renderer);
        }
    }
}
