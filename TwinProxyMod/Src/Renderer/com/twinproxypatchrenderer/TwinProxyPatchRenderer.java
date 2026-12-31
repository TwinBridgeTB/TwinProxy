package com.twinproxypatchrenderer;

import net.fabricmc.api.ClientModInitializer;

// 只负责渲染，连接与协议归 TwinProxyPatch
public class TwinProxyPatchRenderer implements ClientModInitializer {

    public static final String VER = readVer();

    private static String readVer() {
        try {
            return net.fabricmc.loader.api.FabricLoader.getInstance()
                    .getModContainer("twinproxypatchrenderer")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .orElse("?");
        } catch (Throwable t) {
            return "?";
        }
    }

    /** Patch 是核心前置，缺它这边什么都不做，而且要把话说明白 */
    private static boolean patchPresent() {
        try {
            if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("twinproxypatch"))
                return true;
        } catch (Throwable ignored) {
        }
        try {
            Class.forName("com.twinproxypatch.TwinProxyPatch", false,
                    TwinProxyPatchRenderer.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void onInitializeClient() {
        if (!patchPresent()) {
            RLog.info("缺少前置依赖: TwinProxyPatch 未加载，渲染模块拒绝启动");
            System.err.println("[TwinProxyPatchRenderer] 缺少前置依赖: twinproxypatch 未安装或未加载");
            return;
        }
        RLog.info("TwinProxyPatchRenderer " + VER + " 初始化");
        GeoTextureHot.init();
        GeoModelHot.init();
    }
}