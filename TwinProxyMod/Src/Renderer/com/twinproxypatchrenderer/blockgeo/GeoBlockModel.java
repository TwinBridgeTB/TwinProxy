package com.twinproxypatchrenderer.blockgeo;

import java.util.ArrayList;
import java.util.List;

import java.util.Map;

import net.minecraft.class_1058;
import net.minecraft.class_1087;
import net.minecraft.class_10889;
import net.minecraft.class_5819;

// 用 A 端几何替掉资源包里的塌陷模型
public class GeoBlockModel implements class_1087 {

    private final List<class_10889> parts;

    public GeoBlockModel(BlockGeo.StateGeo geo, Map<String, class_1058> sprites) {
        List<class_10889> l = new ArrayList<>(1);
        l.add(new GeoBlockPart(geo, sprites));
        this.parts = l;
    }

    @Override
    public void method_68513(class_5819 random, List<class_10889> out) {
        out.addAll(parts);
    }

    @Override
    public class_1058 method_68511() {
        return parts.isEmpty() ? null : ((GeoBlockPart) parts.get(0)).comp_3752();
    }
}
