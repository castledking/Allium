package codes.castled.allium.chat;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * {@code chat.tokens}: words such as {@code [ping]} or {@code [pos]} that become text in chat and
 * {@code /me}, filled with the writer's placeholders, each with its own permission and an optional
 * hover.
 */
public record ChatTokenSettings(List<Token> tokens) {

    /** Followed by a token's name: may use that token. */
    public static final String PERMISSION = "allium.chat.token.";
    public static final ChatTokenSettings NONE = new ChatTokenSettings(List.of());
    /** Longest a token's text may be once filled in, so a placeholder cannot flood the line. */
    static final int MAX_GLYPHS = 100;
    /** A token's name is part of its permission. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    /**
     * One token: any of {@code match} (lowercase; matched in any case) becomes {@code text}, and
     * {@code hover} (blank for none) is shown over it.
     */
    public record Token(String name, List<String> match, String text, String hover) {
        public Token {
            match = List.copyOf(match);
            hover = hover == null ? "" : hover;
        }

        public String permission() {
            return PERMISSION + name.toLowerCase(Locale.ROOT);
        }
    }

    public ChatTokenSettings {
        tokens = tokens == null ? List.of() : List.copyOf(tokens);
    }

    public static ChatTokenSettings read(ConfigurationSection root, Consumer<String> warn) {
        ConfigurationSection section = root.getConfigurationSection("chat.tokens");
        if (section == null) return NONE;
        List<Token> tokens = new ArrayList<>();
        Set<String> names = new HashSet<>();
        Set<String> taken = new HashSet<>();
        for (String name : section.getKeys(false)) {
            String path = "chat.tokens." + name;
            ConfigurationSection token = section.getConfigurationSection(name);
            if (!NAME.matcher(name).matches() || token == null) {
                warn.accept(path + " is skipped: a token's name is up to 32 letters, digits, - or _, with its text under it.");
                continue;
            }
            if (!names.add(name.toLowerCase(Locale.ROOT))) {
                warn.accept(path + " is skipped: another token already uses that name.");
                continue;
            }
            if (!token.getBoolean("enabled", true)) continue;
            String text = token.getString("text", "");
            if (text == null || text.isBlank()) {
                warn.accept(path + ".text is empty, so the token is skipped.");
                continue;
            }
            List<String> written = token.isList("match") ? token.getStringList("match")
                    : token.isString("match") ? List.of(token.getString("match")) : List.of("[" + name + "]");
            List<String> match = new ArrayList<>();
            for (String one : written) {
                String normal = ChatItemSettings.token(one);
                if (normal == null) {
                    warn.accept(path + ".match: '" + one + "' is skipped: a token is 1 to 32 characters, with no spaces or @.");
                } else if (!taken.add(normal)) {
                    warn.accept(path + ".match: '" + one + "' is skipped: another token already matches it.");
                } else {
                    match.add(normal);
                }
            }
            if (match.isEmpty()) continue;
            tokens.add(new Token(name, match, text, hover(token)));
        }
        return new ChatTokenSettings(tokens);
    }

    /** {@code hover} as one line or a list of lines. */
    private static String hover(ConfigurationSection token) {
        if (token.isList("hover")) return String.join("\n", token.getStringList("hover"));
        String hover = token.getString("hover", "");
        return hover == null ? "" : hover;
    }
}
