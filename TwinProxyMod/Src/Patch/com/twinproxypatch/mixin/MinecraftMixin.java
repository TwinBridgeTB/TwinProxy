package com.twinproxypatch.mixin;

import net.minecraft.class_310;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.lang.reflect.Field;

/* 每帧 tick 排空渲染线程任务队列（断线重连等在渲染线程安全执行）。 */
@Mixin(net.minecraft.class_310.class)
public abstract class MinecraftMixin {

    // v1.1.6.4: 唯一可安全 fail-hard 的注入点,method_1574(tick) 在所有 1.21.x 都存在，
    // 找不到说明映射整体错位，宁可启动即报错也不要静默失去每帧钩子（面板/重连全靠它）。
    // 其余 @Inject（DisconnectedScreen 的 4 个构造器重载）故意保持 require 缺省：那是
    // 跨版本"能挂上哪个就挂哪个"的兼容写法，设 require=1 会在版本缺少某个签名时直接把游戏崩掉。
    @Inject(method = "method_1574", at = @At("HEAD"), require = 1)
    private void twinproxypatch$drainTasks(CallbackInfo ci) {
        com.twinproxypatch.PatchCore.drainRenderTasks();
        // v1.4.1: 每帧钩子（内部按帧数节流做配置热重载等低频维护）
        com.twinproxypatch.PatchCore.onRenderTick();
        // v1.1.7.2: Via 目标协议守卫（异步初始化完成后自动设成 1.21.8）
        com.twinproxypatch.PatchCore.tickViaGuard();
        // v1.1.7.8 临时诊断：进世界后屏幕/玩家/所在区块状态（前 30 秒每 2 秒一条）
        twinproxypatch$diagLevel((net.minecraft.class_310) (Object) this);
        // 准星方块探针：F3 精简时用它拿方块 id 与模型来源
        com.twinproxypatch.RayProbe.tick((net.minecraft.class_310) (Object) this);
    }

    private static int diagTicks = 0;
    private static boolean diagDone = false;

    private void twinproxypatch$diagLevel(net.minecraft.class_310 mc) {
        if (diagDone) return;
        // v1.1.7.9: 菜单阶段不计时,必须检测到 level 之后才开始 30 秒窗口
        if (mc.field_1687 == null) return;
        diagTicks++;
        if (diagTicks > 600) { diagDone = true; return; }
        if (diagTicks % 20 != 0) return;
        try {
            String screen = mc.field_1755 == null ? "null" : mc.field_1755.getClass().getSimpleName();
            String lvl = mc.field_1687 == null ? "no-level" : mc.field_1687.getClass().getSimpleName();
            String pos = "no-player";
            String chunk = "-";
            Object player = mc.field_1724;
            if (player != null) {
                // v1.1.7.8: 坐标一律走反射读 field_6014/5969/6017（直接写会因 @Nullable/fastutil 批注
                // 在编译期引发依赖链，且这些字段名在生产运行期就是 intermediary 名）。
                double x = twinproxypatch$dblField(player, "field_6014", 'x');
                double y = twinproxypatch$dblField(player, "field_5969", 'y');
                double z = twinproxypatch$dblField(player, "field_6017", 'z');
                pos = String.format("%.2f,%.2f,%.2f", x, y, z);
                Object lv = mc.field_1687;
                if (lv != null) {
                    int cx = (int) Math.floor(x) >> 4;
                    int cz = (int) Math.floor(z) >> 4;
                    chunk = cx + "," + cz + twinproxypatch$chunkAt(lv, cx, cz);
                }
            }
            com.twinproxypatch.PatchLog.info("[DIAG] t=" + diagTicks + " screen=" + screen
                    + " level=" + lvl + " pos=" + pos + " chunk=" + chunk);
        } catch (Throwable t) {
            diagDone = true;
            com.twinproxypatch.PatchLog.warn("[DIAG] failed: " + t);
        }
    }

    private static double twinproxypatch$dblField(Object o, String name, char axis) {
        Class<?> c = o.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.getDouble(o);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return -99999.0;
            }
        }
        return -99999.0;
    }

    private static String twinproxypatch$chunkAt(Object level, int cx, int cz) {
        try {
            for (Class<?> c = level.getClass(); c != null; c = c.getSuperclass()) {
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    if (!m.getName().equals("method_8497") || m.getParameterCount() != 2) continue;
                    m.setAccessible(true);
                    Object chunk = m.invoke(level, cx, cz);
                    if (chunk == null) return "=null";
                    for (Class<?> d = chunk.getClass(); d != null; d = d.getSuperclass()) {
                        try {
                            java.lang.reflect.Method e = d.getDeclaredMethod("method_12223");
                            e.setAccessible(true);
                            return ((Boolean) e.invoke(chunk)) ? "=empty" : "=loaded";
                        } catch (NoSuchMethodException ignored) { }
                    }
                    return "=present";
                }
            }
        } catch (Throwable t) {
            return "=err:" + t.getClass().getSimpleName();
        }
        return "=nofn";
    }
}
