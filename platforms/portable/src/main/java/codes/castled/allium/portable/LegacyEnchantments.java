package codes.castled.allium.portable;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Enchantment names that are not registry keys but still turn up in configs: the Bukkit names used
 * before 1.20.5 ({@code damage_all}, {@code durability}, {@code protection_environmental}) and the
 * EssentialsX aliases ({@code sharp}, {@code eff}, {@code fireprot}). Kits imported from Essentials
 * carry them. They are read, never suggested: completions list registry keys only.
 */
public final class LegacyEnchantments {

    /** Before 1.20.5 Sweeping Edge was registered as {@code sweeping}. */
    private static final String SWEEPING_EDGE = "sweeping_edge";
    private static final String SWEEPING_BEFORE_1_20_5 = "sweeping";

    private static final Map<String, String> KEYS = build();

    private LegacyEnchantments() {
    }

    /** The registry key for an old name or alias, or {@code name} itself (lower case) when it is neither. */
    public static String modern(String name) {
        String clean = name.trim().toLowerCase(Locale.ROOT);
        String key = KEYS.get(clean);
        return key == null ? clean : key;
    }

    /** Registry keys to try for an old name or alias, newest first; empty when it is neither. */
    public static List<String> keys(String name) {
        String key = KEYS.get(name.trim().toLowerCase(Locale.ROOT));
        if (key == null) return Collections.emptyList();
        if (key.equals(SWEEPING_EDGE)) return Arrays.asList(SWEEPING_EDGE, SWEEPING_BEFORE_1_20_5);
        return Collections.singletonList(key);
    }

    /** The key a pre-1.20.5 server registers for {@code key}. */
    public static String before1205(String key) {
        if (key.equals(SWEEPING_EDGE)) return SWEEPING_BEFORE_1_20_5;
        if (key.equals("minecraft:" + SWEEPING_EDGE)) return "minecraft:" + SWEEPING_BEFORE_1_20_5;
        return key;
    }

    private static Map<String, String> build() {
        Map<String, String> map = new HashMap<String, String>();
        // Bukkit names before 1.20.5.
        put(map, "sharpness", "damage_all");
        put(map, "bane_of_arthropods", "damage_arthropods");
        put(map, "smite", "damage_undead");
        put(map, "efficiency", "dig_speed");
        put(map, "unbreaking", "durability");
        put(map, "fortune", "loot_bonus_blocks");
        put(map, "looting", "loot_bonus_mobs");
        put(map, "respiration", "oxygen");
        put(map, "protection", "protection_environmental");
        put(map, "blast_protection", "protection_explosions");
        put(map, "feather_falling", "protection_fall");
        put(map, "fire_protection", "protection_fire");
        put(map, "projectile_protection", "protection_projectile");
        put(map, "aqua_affinity", "water_worker");
        put(map, "flame", "arrow_fire");
        put(map, "power", "arrow_damage");
        put(map, "punch", "arrow_knockback");
        put(map, "infinity", "arrow_infinite");
        put(map, "luck_of_the_sea", "luck");
        put(map, SWEEPING_EDGE, SWEEPING_EDGE); // also today's key, so before 1.20.5 it falls back to sweeping
        // EssentialsX aliases (com.earth2me.essentials.Enchantments).
        put(map, "sharpness", "alldamage", "alldmg", "sharp", "dal");
        put(map, "bane_of_arthropods", "ardmg", "baneofarthropods", "baneofarthropod", "arthropod", "dar");
        put(map, "smite", "undeaddamage", "du");
        put(map, "efficiency", "digspeed", "minespeed", "cutspeed", "ds", "eff");
        put(map, "unbreaking", "dura", "d");
        put(map, "thorns", "highcrit", "thorn", "highercrit", "t");
        put(map, "fire_aspect", "fireaspect", "fire", "meleefire", "meleeflame", "fa");
        put(map, "knockback", "kback", "kb", "k");
        put(map, "fortune", "blockslootbonus", "fort", "lbb");
        put(map, "looting", "mobslootbonus", "mobloot", "lbm");
        put(map, "respiration", "breathing", "breath", "o");
        put(map, "protection", "prot", "protect", "p");
        put(map, "blast_protection", "explosionsprotection", "explosionprotection", "expprot", "blastprotection",
                "bprotection", "bprotect", "blastprotect", "pe");
        put(map, "feather_falling", "fallprotection", "fallprot", "featherfall", "featherfalling", "pfa");
        put(map, "fire_protection", "fireprotection", "flameprotection", "fireprotect", "flameprotect", "fireprot",
                "flameprot", "pf");
        put(map, "projectile_protection", "projectileprotection", "projprot", "pp");
        put(map, "silk_touch", "silktouch", "softtouch", "st");
        put(map, "aqua_affinity", "waterworker", "aquaaffinity", "watermine", "ww");
        put(map, "flame", "firearrow", "flamearrow", "af");
        put(map, "power", "arrowdamage", "arrowpower", "ad");
        put(map, "punch", "arrowknockback", "arrowkb", "arrowpunch", "ak");
        put(map, "infinity", "infinitearrows", "infarrows", "infinite", "unlimited", "unlimitedarrows", "ai");
        put(map, "luck_of_the_sea", "luckofsea", "luckofseas", "rodluck");
        put(map, "lure", "rodlure");
        put(map, "depth_strider", "depthstrider", "depth", "strider");
        put(map, "frost_walker", "frostwalker", "frost", "walker");
        put(map, "binding_curse", "bindingcurse", "bindcurse", "binding", "bind");
        put(map, "vanishing_curse", "vanishingcurse", "vanishcurse", "vanishing", "vanish");
        put(map, SWEEPING_EDGE, "sweepingedge", "sweepedge", SWEEPING_BEFORE_1_20_5);
        put(map, "loyalty", "loyal", "return");
        put(map, "impaling", "impale", "oceandamage", "oceandmg");
        put(map, "riptide", "rip", "tide", "launch");
        put(map, "channeling", "channelling", "chanelling", "chaneling", "channel");
        put(map, "multishot", "tripleshot");
        put(map, "quick_charge", "quickcharge", "quickdraw", "fastcharge", "fastdraw");
        put(map, "soul_speed", "soulspeed", "soilspeed", "sandspeed");
        put(map, "swift_sneak", "swiftsneak");
        put(map, "wind_burst", "windburst", "wind", "burst");
        return Collections.unmodifiableMap(map);
    }

    private static void put(Map<String, String> map, String key, String... names) {
        for (String name : names) map.put(name, key);
    }
}
