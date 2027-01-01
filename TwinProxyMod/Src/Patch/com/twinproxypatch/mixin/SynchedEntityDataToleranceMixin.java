package com.twinproxypatch.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/* v1.3.6.8: 客户端把 set_entity_data 应用下去时，assignValue 会校验「这条值的类型跟本版本
   槽位声明的类型是否一致」。A 端 1.21.8 的索引体系跟 B 端 1.21.11 对不上，比如盔甲架 16 号
   在 A 端是 Byte、B 端是 Vec3，客户端直接抛
   IllegalStateException: Invalid entity data item type for field 16 ...
   而这个异常在 tick 里抛，整个连接会被判成「网络协议错误」掉线。
   这里只把「这一条」兜掉，正常的条目照原样走。 */
@Mixin(net.minecraft.class_2945.class)
public abstract class SynchedEntityDataToleranceMixin {

    @Redirect(method = "method_12779", require = 1,
              at = @At(value = "INVOKE",
                       target = "Lnet/minecraft/class_2945;method_12785(Lnet/minecraft/class_2945$class_2946;Lnet/minecraft/class_2945$class_7834;)V"))
    private static void twinproxy_assignSafe(net.minecraft.class_2945 self,
                                             net.minecraft.class_2945.class_2946 item,
                                             net.minecraft.class_2945.class_7834 value) {
        try {
            com.twinproxypatch.EntityMetaHandle.assign().invoke(self, item, value);
        } catch (Throwable t) {
            com.twinproxypatch.EntityMetaHandle.skip(t);
        }
    }
}
