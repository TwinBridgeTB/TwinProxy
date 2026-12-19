package com.twinproxypatch.mixin;

import net.minecraft.class_2600;
import net.minecraft.class_2790;
import net.minecraft.class_310;
import net.minecraft.class_8674;
import net.minecraft.class_8705;
import net.minecraft.class_8732;
import net.minecraft.class_8734;
import net.minecraft.class_9173;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/* 包装 ClientConfigurationPacketListenerImpl.handleRegistryData / handleUpdateTags： */
@Mixin(net.minecraft.class_8674.class)
public class ClientConfigurationPacketListenerImplMixin {

    /** registryDataCollector */
    @Shadow
    @Final
    private net.minecraft.class_9173 field_48766;

    /* v1.1.7.1 诊断：mixin 类被加载 = 目标 class_8674 加载时 mixin 应用成功。 */
    static {
        com.twinproxypatch.PatchLog.info("[reg-mixin] ClientConfigurationPacketListenerImplMixin loaded");
    }

    /* 覆盖原 handleRegistryData，加入注册表级容错（可配置开关）。 */
    @Overwrite
    public void method_52795(net.minecraft.class_8734 packet) {
        try {
            twinHandleRegistry(packet);
        } catch (Throwable t) {
            com.twinproxypatch.PatchLog.error("[reg-mixin] handleRegistryData 顶层异常: " + t);
            java.io.StringWriter sw = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(sw));
            for (String line : sw.toString().split("\n")) {
                com.twinproxypatch.PatchLog.error("  " + line.trim());
            }
        }
    }

    /** v1.1.7.2: 打点拆分,能区分"mixin 没挂上"与"挂上了但走错分支" */
    private void twinHandleRegistry(net.minecraft.class_8734 packet) {
        try {
            com.twinproxypatch.PatchLog.info("[reg-mixin] handleRegistryData enter key=" + packet.comp_2258());
        } catch (Throwable ignored) {
        }
        // v1.1.7.2: 用 serverInfo 判定单人/多人（配置阶段 mc.getCurrentServer() 恒为 null）
        boolean single;
        try {
            net.minecraft.class_642 info = serverInfoOf(this);
            com.twinproxypatch.PatchCore.noteServerInfo(info);
            single = info == null;
            com.twinproxypatch.PatchCore.markServerMode(single);
        } catch (Throwable t) {
            com.twinproxypatch.PatchLog.warn("[reg-mixin] 单人判定异常（按多人处理）: " + t);
            single = false;
            com.twinproxypatch.PatchCore.markServerMode(false);
        }
        com.twinproxypatch.PatchLog.info("[reg-mixin] single=" + single + " key=" + packet.comp_2258());
        if (single) {
            net.minecraft.class_2600.method_11074(
                packet, (net.minecraft.class_8732) (Object) this,
                net.minecraft.class_310.method_1551().method_74186());
            this.field_48766.method_56583(packet.comp_2258(), packet.comp_2259());
            return;
        }
        boolean skip;
        try {
            skip = com.twinproxypatch.PatchCore.skipRegistryEnabled();
        } catch (Throwable t) {
            com.twinproxypatch.PatchLog.warn("[reg-mixin] 容错开关异常（按开处理）: " + t);
            skip = true;
        }
        com.twinproxypatch.PatchLog.info("[reg-mixin] registry skip=" + skip + " key=" + packet.comp_2258());
        if (skip) {
            try {
                net.minecraft.class_2600.method_11074(
                    packet, (net.minecraft.class_8732) (Object) this,
                    net.minecraft.class_310.method_1551().method_74186());
                this.field_48766.method_56583(packet.comp_2258(), packet.comp_2259());
                logRegistry(packet, "on");
                com.twinproxypatch.PatchCore.onConnected();
                com.twinproxypatch.PatchCore.onRegistryOk(String.valueOf(packet.comp_2258()));
            } catch (Throwable t) {
                com.twinproxypatch.PatchCore.onRegistrySkip(String.valueOf(packet.comp_2258()), t);
            }
        } else {
            net.minecraft.class_2600.method_11074(
                packet, (net.minecraft.class_8732) (Object) this,
                net.minecraft.class_310.method_1551().method_74186());
            this.field_48766.method_56583(packet.comp_2258(), packet.comp_2259());
            logRegistry(packet, "off");
        }
    }

    /** 取 listener 的 serverInfo（class_8673.field_45590）：null=单人世界，非 null=多人服务器 */
    private static net.minecraft.class_642 serverInfoOf(Object listener) {
        Class<?> c = listener.getClass();
        while (c != null) {
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (f.getType() == net.minecraft.class_642.class) {
                    try {
                        f.setAccessible(true);
                        return (net.minecraft.class_642) f.get(listener);
                    } catch (Throwable ignored) {
                        return null;
                    }
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    /* 覆盖原 handleUpdateTags，tag 数据失败只跳过不断连（可配置开关）。 */
    @Overwrite
    public void method_11126(net.minecraft.class_2790 packet) {
        if (com.twinproxypatch.PatchCore.isSinglePlayer()) {
            net.minecraft.class_2600.method_11074(
                packet, (net.minecraft.class_8705) (Object) this,
                net.minecraft.class_310.method_1551().method_74186());
            this.field_48766.method_56586(packet.method_12000());
            return;
        }
        if (com.twinproxypatch.PatchCore.skipTagsEnabled()) {
            try {
                net.minecraft.class_2600.method_11074(
                    packet, (net.minecraft.class_8705) (Object) this,
                    net.minecraft.class_310.method_1551().method_74186());
                this.field_48766.method_56586(packet.method_12000());
                com.twinproxypatch.PatchCore.onConnected();
                com.twinproxypatch.PatchCore.onTagsOk();
            } catch (Throwable t) {
                com.twinproxypatch.PatchCore.onTagSkip(t);
            }
        } else {
            net.minecraft.class_2600.method_11074(
                packet, (net.minecraft.class_8705) (Object) this,
                net.minecraft.class_310.method_1551().method_74186());
            this.field_48766.method_56586(packet.method_12000());
        }
    }

    /* v1.1.7.0 诊断：确认 1.21.11 客户端是否真的收到 Via 转发过来的注册表包、 */
    private static void logRegistry(net.minecraft.class_8734 packet, String tag) {
        try {
            java.util.List<?> entries = packet.comp_2259();
            com.twinproxypatch.PatchLog.info("registry-relay[" + tag + "] key="
                    + packet.comp_2258() + " entries=" + (entries == null ? -1 : entries.size()));
        } catch (Throwable t) {
            com.twinproxypatch.PatchLog.warn("registry-relay log failed: " + t);
        }
    }
}
