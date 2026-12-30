package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativePlayerInfo;

import java.util.Locale;

/** Display labels for command replies. Keep registry ids for lookups, commands and storage. */
final class NativeNames {
    private NativeNames() {}

    /** As on Paper, spectator becomes Spectator and minecraft:diamond_leggings becomes Diamond Leggings. */
    static String title(String id) {
        String path = id.substring(id.indexOf(':') + 1).toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        for (String part : path.split("[_\\s]+")) {
            if (part.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return out.toString();
    }

    /** Custom names retain their spelling. The message template supplies the highlight colour. */
    static String item(String id, String customName) {
        if (customName != null) {
            String plain = NativePlayerInfo.stripColorCodes(customName).replaceAll("\\p{Cntrl}", " ").trim();
            if (!plain.isEmpty()) return plain;
        }
        return title(id);
    }
}
