package codes.castled.allium.text;

import net.kyori.adventure.text.Component;

/**
 * Allium's formatted text as an Adventure {@link Component}, for Paper-only code (dialogs). Only
 * call it where Adventure is on the classpath.
 */
public final class AdventureText {

    private AdventureText() {
    }

    public static Component of(FormattedText text) {
        return AdventureTextBridge.toComponent(text);
    }

    /** Language-file text with colour codes and hex/gradient tags. */
    public static Component parse(String text) {
        return of(TextFormatter.parse(text));
    }
}
