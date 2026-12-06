package codes.castled.allium.portable.update;

import java.util.Locale;

/** The Allium JAR a server runs, which decides the release asset and which release notes apply. */
public enum UpdatePlatform {
    PAPER("Paper, Spigot and Purpur", "Allium-Paper-", "plugin.yml"),
    LEGACY("Legacy Bukkit", "Allium-Legacy-", "plugin.yml"),
    FABRIC("Fabric", "Allium-Fabric-", "fabric.mod.json"),
    NEOFORGE("NeoForge", "Allium-NeoForge-", "META-INF/neoforge.mods.toml");

    public final String label;
    private final String assetPrefix;
    public final String descriptor;

    UpdatePlatform(String label, String assetPrefix, String descriptor) {
        this.label = label;
        this.assetPrefix = assetPrefix;
        this.descriptor = descriptor;
    }

    /** The release asset for this platform, such as {@code Allium-Paper-1.1.0.jar}. */
    public String assetName(ReleaseVersion version) {
        return assetPrefix + version + ".jar";
    }

    public boolean isBukkit() {
        return this == PAPER || this == LEGACY;
    }

    /**
     * Whether a release-notes section with this heading concerns this platform. Headings name the
     * platforms they cover ("Paper, Spigot, Purpur, and Folia", "Legacy Bukkit", "Fabric and
     * NeoForge"); a heading that names none ("All platforms", "Highlights") covers every platform.
     * Download and installation sections are never shown: the updater does that part.
     */
    public boolean coversHeading(String heading) {
        String h = heading.toLowerCase(Locale.ROOT);
        if (h.contains("download") || h.contains("install")) return false;
        String withoutLegacy = h.replace("legacy bukkit", "legacy");
        boolean legacy = h.contains("legacy");
        boolean modern = withoutLegacy.contains("paper") || withoutLegacy.contains("spigot") || withoutLegacy.contains("purpur")
                || withoutLegacy.contains("folia") || withoutLegacy.contains("bukkit");
        boolean fabric = h.contains("fabric");
        boolean neoforge = h.contains("neoforge");
        boolean addons = h.contains("addon");
        if (!legacy && !modern && !fabric && !neoforge && !addons) return true;
        switch (this) {
            case PAPER: return modern || addons;
            case LEGACY: return legacy;
            case FABRIC: return fabric;
            case NEOFORGE: return neoforge;
            default: return false;
        }
    }
}
