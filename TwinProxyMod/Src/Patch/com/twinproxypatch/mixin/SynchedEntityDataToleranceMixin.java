package com.twinproxypatch.mixin;

import java.util.ArrayList;
import java.util.List;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

/* 客户端把 set_entity_data 应用下去时有两道坎，都能把整条连接判成「网络协议错误」：
   1) method_12779 第一句就是 field_13331[comp_1115] 取槽位定义，A 端实体比 B 端多出槽位时
      （例如 9 号，B 端数组长度 9）直接 ArrayIndexOutOfBoundsException，比 assignValue 更早；
   2) assignValue 校验「这条值的类型跟本版本槽位声明是否一致」，A 端 1.21.8 与 B 端 1.21.11
      的索引体系不同（盔甲架 16 号 A 端 Byte、B 端 Vec3），抛 IllegalStateException。
   这里把越界那条、类型不符那条各自兜掉，正常条目照原样走。 */
@Mixin(net.minecraft.class_2945.class)
public abstract class SynchedEntityDataToleranceMixin {

    // 槽位定义表，长度就是本版本这个实体拥有几号槽位
    @Shadow @Final private net.minecraft.class_2945.class_2946<?>[] field_13331;
    // 这条元数据属于哪个实体
    @Shadow @Final private net.minecraft.class_9221 field_13333;

    /* v1.3.7.1: 入口先把 list 里超出本版本槽位数的条目剔掉，剩下交给原版循环。
       v1.3.7.2: 盔甲架 16 号在 A 端 1.21.8 是 Byte 标志位（隐形/无底座/标记点），
       B 端同号已经是 Vec3 姿态，直接丢会让原本隐形的称号盔甲架变成又大又有底座。
       这条不丢，改写到 B 端自己的标志位 field_7107 上。 */
    @ModifyVariable(method = "method_12779", at = @At("HEAD"),
                    argsOnly = true, require = 1)
    private List<net.minecraft.class_2945.class_7834<?>> twinproxy_dropOutOfRange(
            List<net.minecraft.class_2945.class_7834<?>> packed) {
        if (packed == null || packed.isEmpty()) return packed;
        int size = this.field_13331 == null ? 0 : this.field_13331.length;
        boolean isArmorStand = this.field_13333 instanceof net.minecraft.class_1531;
        ArrayList<net.minecraft.class_2945.class_7834<?>> kept = new ArrayList<>(packed.size());
        boolean changed = false;
        for (net.minecraft.class_2945.class_7834<?> d : packed) {
            if (d == null) continue;
            int id = d.comp_1115();
            Object v = d.comp_1117();
            // 盔甲架标志位：A 端 16 号 Byte，bit 0x10 标记点 / 0x20 隐形
            if (isArmorStand && id == 16 && v instanceof Byte bb && (bb & 0x30) != 0) {
                kept.add(net.minecraft.class_2945.class_7834.method_46360(
                        net.minecraft.class_1531.field_7107, bb));
                changed = true;
                com.twinproxypatch.EntityMetaHandle.remapped(bb);
                continue;
            }
            if (id < 0 || id >= size) {
                changed = true;
                com.twinproxypatch.EntityMetaHandle.skipOutOfRange(id, size);
                continue;
            }
            kept.add(d);
        }
        return changed ? kept : packed;
    }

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
