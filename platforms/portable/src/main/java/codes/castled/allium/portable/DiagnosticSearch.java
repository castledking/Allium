package codes.castled.allium.portable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/** Literal name matching for the diagnostic catalogues. */
public final class DiagnosticSearch {
    public static final String FLAG = "--search";
    private static final int MAX_SHOWN = 12;

    private DiagnosticSearch() {}

    public static boolean barePlaceholderKeyword(String text, char separator) {
        return text.indexOf(separator) < 0 && text.matches("[a-zA-Z0-9_.-]+");
    }

    public static List<String> matches(Collection<String> names, String keyword) {
        String query = normalize(keyword);
        TreeSet<String> matches = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (!query.isEmpty()) {
            for (String name : names) {
                if (normalize(name).contains(query)) matches.add(name);
            }
        }
        return new ArrayList<>(matches);
    }

    public static String shown(List<String> matches) {
        return String.join(", ", matches.subList(0, shownCount(matches)));
    }

    public static int shownCount(List<String> matches) {
        return Math.min(matches.size(), MAX_SHOWN);
    }

    private static String normalize(String text) {
        String value = text.trim();
        if (value.startsWith("/") || value.startsWith("%")) value = value.substring(1);
        if (value.endsWith("%")) value = value.substring(0, value.length() - 1);
        return value.toLowerCase(Locale.ROOT);
    }
}
