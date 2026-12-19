package com.twinproxypatch;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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

    private static final Map<Integer, String> NAME_BY_ID = new HashMap<Integer, String>();
    private static final Map<String, Integer> ID_BY_NAME = new HashMap<String, Integer>();
    private static final Map<Integer, Integer> TYPE_BY_ENTITY = new ConcurrentHashMap<Integer, Integer>();

    private GeoEntityMap() {
    }

    public static String typeNameForOldId(int id) {
        return NAME_BY_ID.get(id);
    }

    public static Integer idForName(String name) {
        return name == null ? null : ID_BY_NAME.get(name.toUpperCase(Locale.ROOT));
    }

    public static boolean isCustom(int id) {
        return id >= MIN && id <= MAX;
    }

    public static void record(int entityId, int typeId) {
        if (isCustom(typeId)) {
            TYPE_BY_ENTITY.put(entityId, typeId);
        }
    }

    public static void forget(int entityId) {
        TYPE_BY_ENTITY.remove(entityId);
    }

    public static Integer getType(int entityId) {
        return TYPE_BY_ENTITY.get(entityId);
    }

    static {
        for (int i = 0; i < TYPE_NAMES.length; i++) {
            int id = MIN + i;
            String upper = TYPE_NAMES[i].toUpperCase(Locale.ROOT);
            NAME_BY_ID.put(id, upper);
            ID_BY_NAME.put(upper, id);
        }
    }
}
