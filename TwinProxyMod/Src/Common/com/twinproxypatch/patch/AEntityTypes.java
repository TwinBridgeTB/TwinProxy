package com.twinproxypatch.patch;

import java.util.HashMap;
import java.util.Map;

/* A 端（1.21.8）实体类型 id -> 名字，共 151 项。
   B 端（1.21.11）新增 CAMEL_HUSK/COPPER_GOLEM/MANNEQUIN/NAUTILUS/PARCHED/ZOMBIE_NAUTILUS
   插在中途，两端 id 有 131/151 错位，所以不能拿 A 端 id 直接查 B 端注册表。
   151 往上 A 端没有 vanilla 类型，走 GeoEntityMap 的借用名。 */
public final class AEntityTypes {

    private static final String[] NAMES = new String[]{
            "acacia_boat", "acacia_chest_boat", "allay", "area_effect_cloud", "armadillo", "armor_stand",
            "arrow", "axolotl", "bamboo_chest_raft", "bamboo_raft", "bat", "bee",
            "birch_boat", "birch_chest_boat", "blaze", "block_display", "bogged", "breeze",
            "breeze_wind_charge", "camel", "cat", "cave_spider", "cherry_boat", "cherry_chest_boat",
            "chest_minecart", "chicken", "cod", "command_block_minecart", "cow", "creaking",
            "creeper", "dark_oak_boat", "dark_oak_chest_boat", "dolphin", "donkey", "dragon_fireball",
            "drowned", "egg", "elder_guardian", "enderman", "endermite", "ender_dragon",
            "ender_pearl", "end_crystal", "evoker", "evoker_fangs", "experience_bottle", "experience_orb",
            "eye_of_ender", "falling_block", "fireball", "firework_rocket", "fox", "frog",
            "furnace_minecart", "ghast", "happy_ghast", "giant", "glow_item_frame", "glow_squid",
            "goat", "guardian", "hoglin", "hopper_minecart", "horse", "husk",
            "illusioner", "interaction", "iron_golem", "item", "item_display", "item_frame",
            "jungle_boat", "jungle_chest_boat", "leash_knot", "lightning_bolt", "llama", "llama_spit",
            "magma_cube", "mangrove_boat", "mangrove_chest_boat", "marker", "minecart", "mooshroom",
            "mule", "oak_boat", "oak_chest_boat", "ocelot", "ominous_item_spawner", "painting",
            "pale_oak_boat", "pale_oak_chest_boat", "panda", "parrot", "phantom", "pig",
            "piglin", "piglin_brute", "pillager", "polar_bear", "splash_potion", "lingering_potion",
            "pufferfish", "rabbit", "ravager", "salmon", "sheep", "shulker",
            "shulker_bullet", "silverfish", "skeleton", "skeleton_horse", "slime", "small_fireball",
            "sniffer", "snowball", "snow_golem", "spawner_minecart", "spectral_arrow", "spider",
            "spruce_boat", "spruce_chest_boat", "squid", "stray", "strider", "tadpole",
            "text_display", "tnt", "tnt_minecart", "trader_llama", "trident", "tropical_fish",
            "turtle", "vex", "villager", "vindicator", "wandering_trader", "warden",
            "wind_charge", "witch", "wither", "wither_skeleton", "wither_skull", "wolf",
            "zoglin", "zombie", "zombie_horse", "zombie_villager", "zombified_piglin", "player",
            "fishing_bobber"
    };

    private static final Map<String, Integer> ID_BY_NAME = new HashMap<String, Integer>();

    static {
        for (int i = 0; i < NAMES.length; i++)
            ID_BY_NAME.put(NAMES[i], i);
    }

    private AEntityTypes() {
    }

    public static String nameOf(int id) {
        return id >= 0 && id < NAMES.length ? NAMES[id] : null;
    }

    public static Integer idOf(String name) {
        return name == null ? null : ID_BY_NAME.get(name);
    }

    public static int count() {
        return NAMES.length;
    }
}
