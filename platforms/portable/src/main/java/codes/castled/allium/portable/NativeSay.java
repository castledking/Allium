package codes.castled.allium.portable;

import java.util.function.Consumer;

/**
 * A reply named by a lang key. Platforms with Allium's lang files (Fabric, NeoForge) show the key's
 * own words, colours and sound; {@link #plain(Consumer)} shows {@code text} with its {@code {name}}
 * placeholders filled in, for callers that format messages themselves.
 */
public interface NativeSay {
    void say(String key, String text, String... placeholders);

    /** Replies with the plain English text. */
    static NativeSay plain(final Consumer<String> reply) {
        return new NativeSay() {
            @Override
            public void say(String key, String text, String... placeholders) {
                reply.accept(fill(text, placeholders));
            }
        };
    }

    /** {@code text} with each {@code {token}, value} pair replaced. */
    static String fill(String text, String... placeholders) {
        String out = text;
        for (int i = 0; i + 1 < placeholders.length; i += 2) {
            if (placeholders[i] != null) out = out.replace(placeholders[i], placeholders[i + 1] == null ? "" : placeholders[i + 1]);
        }
        return out;
    }
}
