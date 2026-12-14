package codes.castled.allium.message;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Picks the language file for a player's client language ({@code settings.per-player-locale}).
 * The client sends names such as {@code zh_cn} or {@code es_mx}: a file with the same name wins,
 * then the server's own locale if it is the same language, then another file of that language
 * ({@code es_mx} reads {@code es_ES}), else the server's locale.
 */
public final class ClientLocales {
    private ClientLocales() {}

    public static String match(String client, Collection<String> available, String server) {
        if (client == null) return server;
        String wanted = client.trim().replace('-', '_').toLowerCase(Locale.ROOT);
        if (wanted.isEmpty()) return server;
        if (server != null && server.toLowerCase(Locale.ROOT).equals(wanted)) return server;
        List<String> names = new ArrayList<String>(available);
        Collections.sort(names);
        for (String name : names) {
            if (name.toLowerCase(Locale.ROOT).equals(wanted)) return name;
        }
        String language = language(wanted);
        if (server != null && language(server).equals(language)) return server;
        for (String name : names) {
            if (language(name).equals(language)) return name;
        }
        return server;
    }

    private static String language(String locale) {
        String lower = locale.toLowerCase(Locale.ROOT);
        int split = lower.indexOf('_');
        return split < 0 ? lower : lower.substring(0, split);
    }
}
