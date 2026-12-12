package codes.castled.allium.message;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Resolves named colors in language templates before message values are substituted. */
public final class LanguagePalette {
    private static final Pattern TOKEN = Pattern.compile("\\{(color:)?([a-z]+)}");
    private static final Pattern COLOR = Pattern.compile("&(?:[0-9a-fA-F]|#[0-9a-fA-F]{6})");
    private static final Pattern HEX_TAG = Pattern.compile("<(#[0-9a-fA-F]{6})>");
    public static final LanguagePalette DEFAULT = new LanguagePalette(defaultColors());

    private final Map<String, String> colors;

    private LanguagePalette(Map<String, String> colors) {
        this.colors = Collections.unmodifiableMap(colors);
    }

    private static Map<String, String> defaultColors() {
        Map<String, String> colors = new LinkedHashMap<>();
        colors.put("primary", "&7");
        colors.put("secondary", "&5");
        colors.put("highlight", "&f");
        colors.put("accent", "&d");
        colors.put("muted", "&8");
        colors.put("heading", "&6");
        colors.put("action", "&b");
        colors.put("success", "&a");
        colors.put("warning", "&e");
        colors.put("error", "&c");
        colors.put("critical", "&4");
        return colors;
    }

    public Map<String, String> colors() {
        return colors;
    }

    /** Applies the locale's valid overrides to this palette, leaving other colors inherited. */
    public LanguagePalette withOverrides(Function<String, String> lookup) {
        Map<String, String> updated = new LinkedHashMap<>(colors);
        for (String name : colors.keySet()) {
            String configured = lookup.apply(name);
            if (configured == null) continue;
            Matcher tag = HEX_TAG.matcher(configured);
            if (tag.matches()) configured = "&" + tag.group(1);
            if (COLOR.matcher(configured).matches()) updated.put(name, configured);
        }
        return updated.equals(colors) ? this : new LanguagePalette(updated);
    }

    public String apply(String key, String text) {
        if (text == null || text.indexOf('{') < 0) return text;
        Matcher tokens = TOKEN.matcher(text);
        StringBuffer result = new StringBuffer(text.length());
        String reserved = reservedValue(key);
        while (tokens.find()) {
            String name = tokens.group(2);
            String color = colors.get(name);
            if (color != null && (tokens.group(1) != null || !name.equals(reserved))) {
                tokens.appendReplacement(result, color);
            }
        }
        return tokens.appendTail(result).toString();
    }

    /** Old, unedited stock text inherits the palette too. Explicit edits retain their inline codes. */
    public String apply(String key, String text, String bundled) {
        if (this != DEFAULT && bundled != null && DEFAULT.apply(key, bundled).equals(text)) {
            return apply(key, bundled);
        }
        return apply(key, text);
    }

    // These shipped messages predate the palette and already use one of its names as a value.
    // A color with the same name can still be used there with the explicit {color:name} syntax.
    private static String reservedValue(String key) {
        switch (key) {
            case "core.dump.failed": return "error";
            case "info.whois.flags": return "muted";
            case "item.give.warning": return "warning";
            case "moderation.discipline.success":
            case "creative.restricted":
            case "tool.powertool.invalid-action":
            case "tool.powertool.action-added":
            case "tool.powertool.action-set":
            case "tool.powertool.info-action": return "action";
            default: return null;
        }
    }
}
