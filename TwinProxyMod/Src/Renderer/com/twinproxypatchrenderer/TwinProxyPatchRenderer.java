package com.twinproxypatchrenderer;

import net.fabricmc.api.ClientModInitializer;

// 只负责渲染，连接与协议归 TwinProxyPatch
public class TwinProxyPatchRenderer implements ClientModInitializer {

    public static final String VER = "1.3.1.18";

    @Override
    public void onInitializeClient() {
        RLog.info("TwinProxyPatchRenderer " + VER + " 初始化");
        GeoTextureHot.init();
        GeoModelHot.init();
    }
}