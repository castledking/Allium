package codes.castled.allium.item;

import codes.castled.allium.text.TextFormatter;
import codes.castled.allium.text.TextSender;
import org.bukkit.ChatColor;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.inventory.ItemStack;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Applies legacy and MiniMessage colour permissions to the actual anvil result. */
public final class AnvilColorListener implements Listener {
    private static final String ROOT = "allium.anvil.";
    private static final Pattern FORMATTING = Pattern.compile(
            "(?i)[&§]x(?:[&§][0-9a-f]){6}|[&§]#[0-9a-f]{6}|[&§][0-9a-fk-or]|#[0-9a-f]{6}|</?[^<>\\r\\n]+>");
    private static final Map<String, String> DECORATIONS = Map.ofEntries(
            Map.entry("b", "bold"), Map.entry("bold", "bold"), Map.entry("i", "italic"), Map.entry("em", "italic"),
            Map.entry("italic", "italic"), Map.entry("u", "underline"), Map.entry("underlined", "underline"),
            Map.entry("st", "strikethrough"), Map.entry("strikethrough", "strikethrough"),
            Map.entry("obf", "obfuscated"), Map.entry("obfuscated", "obfuscated"), Map.entry("reset", "reset"),
            Map.entry("r", "reset"));
    private static final Set<String> PAINT = Set.of("gradient", "rainbow");

    @EventHandler(priority = EventPriority.HIGH)
    public void prepare(PrepareAnvilEvent event) {
        ItemStack result = event.getResult();
        if (result == null || result.getType().isAir()) return;
        String outputName = displayName(result);
        if (Objects.equals(outputName, displayName(event.getInventory().getItem(0)))) return;
        String typed;
        try {
            typed = event.getInventory().getRenameText();
        } catch (LinkageError unavailable) {
            typed = null;
        }
        String source = typed == null || typed.isEmpty() ? outputName : typed;
        if (source == null || !FORMATTING.matcher(source).find()) return;
        var formatted = TextFormatter.parse(filter(source, event.getView().getPlayer()::hasPermission));
        if (formatted.isEmpty() || formatted.toPlainText().equals(source)) return;

        ItemStack renamed = result.clone();
        var meta = renamed.getItemMeta();
        if (meta == null) return;
        boolean dyed = formatted.glyphs().stream().anyMatch(glyph -> glyph.rgb() != -1);
        TextSender.itemDisplayName(meta, formatted, dyed);
        renamed.setItemMeta(meta);
        event.setResult(renamed);
    }

    static String filter(String source, Predicate<String> permission) {
        return FORMATTING.matcher(source).replaceAll(match -> java.util.regex.Matcher.quoteReplacement(
                allowed(match.group(), permission) ? match.group() : ""));
    }

    private static boolean allowed(String token, Predicate<String> permission) {
        String value = token.toLowerCase(Locale.ROOT);
        char first = value.charAt(0);
        if (first == '<') {
            String tag = value.substring(value.startsWith("</") ? 2 : 1, value.length() - 1).trim();
            String[] parts = tag.split(":", 2);
            String name = parts[0];
            boolean colorTag = name.equals("color") || name.equals("c");
            String color = colorTag && parts.length == 2 ? parts[1].trim() : name;
            if (PAINT.contains(name)) return mini(permission, name, null);
            if (DECORATIONS.containsKey(name)) return mini(permission, "format", DECORATIONS.get(name));
            if (colorTag || color.startsWith("#") || TextFormatter.namedColorLegacyChar(color) != '\0') {
                return mini(permission, "color", color.startsWith("#") ? "hex" : color);
            }
            // Item names accept text styling only. Preserve unfamiliar tags as literal text.
            return !Set.of("shift", "pulse", "sparkle").contains(name);
        }
        if (first == '#' || value.length() > 2) return family(permission, "color", "hex");
        ChatColor code = ChatColor.getByChar(value.charAt(1));
        if (code == null) return false;
        String name = code.name().toLowerCase(Locale.ROOT);
        return code.isColor() ? family(permission, "color", name)
                : family(permission, "format", name) || code == ChatColor.MAGIC && permission.test(ROOT + "format.obfuscated");
    }

    private static boolean mini(Predicate<String> permission, String kind, String detail) {
        if (permission.test(ROOT + "minimessage.*")) return true;
        return permission.test(ROOT + "minimessage") && family(permission, "minimessage." + kind, detail);
    }

    private static boolean family(Predicate<String> permission, String kind, String detail) {
        String prefix = ROOT + kind;
        return permission.test(prefix) || permission.test(prefix + ".*")
                || detail != null && permission.test(prefix + "." + detail);
    }

    private static String displayName(ItemStack item) {
        var meta = item == null ? null : item.getItemMeta();
        return meta == null || !meta.hasDisplayName() ? null : meta.getDisplayName();
    }
}
