package com.twinproxypatch;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 基岩自定义实体 id ↔ 原版实体类型名。
 * 151..213 是服务端自定义段，映射到 63 个原版生物兜底。
 */
public final class GeoEntityMap {

    public static final int MIN = 151;
    public static final int MAX = 213;

    private static final String[] TYPE_NAMES = new String[]{
            "axolotl", "allay", "armadillo", "bat", "bee", "bogged", "breeze",
            "camel", "cave_spider", "cod", "creaking", "dolphin", "donkey",
            "drowned", "elder_guardian", "endermite", "evoker", "fox", "frog",
            "ghast", "glow_squid", "goat", "guardian", "hoglin", "husk",
            "illusioner", "llama", "magma_cube", "mooshroom", "mule", "ocelot",
            "panda", "parrot", "phantom", "piglin", "piglin_brute", "pillager",
            "polar_bear", "pufferfish", "rabbit", "ravager", "salmon", "shulker",
            "silverfish", "skeleton_horse", "slime", "sniffer", "snow_golem",
            "squid", "stray", "strider", "tadpole", "trader_llama",
            "tropical_fish", "turtle", "vex", "vindicator", "wandering_trader",
            "warden", "witch", "wither_skeleton", "zoglin", "zombie_horse"
    };

    /* v1.3.6.7: 只剩查名这一条真用途。原来还有一张 TYPE_BY_ENTITY 表配 record/getType/forget，
       全仓没有任何读者，却让每个 add_entity 包白写一次 ConcurrentHashMap；
       ID_BY_NAME 也只为没人调的 idForName 活着，一并清掉。
       实体 id 表现由 Renderer 的 GeoEntityRegistry 维护。 */
    private static final Map<Integer, String> NAME_BY_ID = new HashMap<Integer, String>();

    private GeoEntityMap() {
    }

    public static String typeNameForOldId(int id) {
        return NAME_BY_ID.get(id);
    }

    static {
        for (int i = 0; i < TYPE_NAMES.length; i++) {
            NAME_BY_ID.put(MIN + i, TYPE_NAMES[i].toUpperCase(Locale.ROOT));
        }
    }
}
