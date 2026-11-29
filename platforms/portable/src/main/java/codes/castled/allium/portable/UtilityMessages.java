package codes.castled.allium.portable;

/** Shared command output for adapters that run on different Java and Minecraft versions. */
public final class UtilityMessages {
    private static volatile NativeConfig lang;

    private UtilityMessages() {}

    /** Fabric and NeoForge format {@code /ping} and {@code /coords} through their lang file; Bukkit leaves this unset. */
    public static void useLang(NativeConfig config) {
        lang = config;
    }

    public static String version(String version, String platform, String game) {
        return "Allium " + version + " on " + platform + " (Minecraft " + game + ")";
    }

    public static String ping(String player, int latency) {
        NativeConfig config = lang;
        if (config != null) {
            return config.format("utility.ping-other", "{prefix} &f{player}&a's ping: &f{ping}ms&a.",
                    "{player}", player, "{ping}", Integer.toString(latency));
        }
        return player + " has " + latency + " ms latency.";
    }

    public static String coordinates(String player, int x, int y, int z, String world) {
        NativeConfig config = lang;
        if (config != null) {
            return config.format("utility.coords-native", "{prefix} &f{player} &7is at &f{x}, {y}, {z} &7in &f{world}&7.",
                    "{player}", player, "{x}", Integer.toString(x), "{y}", Integer.toString(y), "{z}", Integer.toString(z),
                    "{world}", world.startsWith("minecraft:") ? world.substring("minecraft:".length()) : world);
        }
        return player + " is at " + x + ", " + y + ", " + z + " in " + world + ".";
    }

    public static String depth(int y, int seaLevel) {
        int diff = y - seaLevel;
        if (diff == 0) {
            return "You are at sea level (Y=" + seaLevel + ").";
        }
        if (diff > 0) {
            return "You are " + diff + " block(s) above sea level (Y=" + y + ").";
        }
        return "You are " + (-diff) + " block(s) below sea level (Y=" + y + ").";
    }
}
