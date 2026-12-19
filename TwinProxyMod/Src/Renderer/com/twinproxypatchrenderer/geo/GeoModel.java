package com.twinproxypatchrenderer.geo;

import net.minecraft.class_583;
import net.minecraft.class_630;
import net.minecraft.class_10042;

import java.util.LinkedHashMap;
import java.util.Map;

// 活体渲染状态下的通用几何模型
public class GeoModel extends class_583<class_10042> {

    public final Map<String, class_630> parts;
    public final Map<String, float[]> base;
    public final int animId;

    public GeoModel(class_630 root, Map<String, class_630> parts, Map<String, float[]> base, int animId) {
        // 走模型贴图层，否则 layer 取不到
        super(root, net.minecraft.class_12249::method_75998);
        this.parts = parts != null ? parts : new LinkedHashMap<>();
        this.base = base != null ? base : new LinkedHashMap<>();
        this.animId = animId;
    }
}
