package codes.castled.allium.customtext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Allium's text files ({@code info.txt}, {@code custom.txt}, {@code motd.txt}, {@code rules.txt}), in
 * Essentials' layout so existing files carry over:
 * a line {@code #vote,voting} starts the section {@code vote} (also reachable as {@code voting}),
 * lines before the first section are the index, and {@code ##} starts a comment line. Section
 * names are case-insensitive and spaces in them become underscores, as in Essentials.
 * {@code !#vote,votes} declares the section the same way and also asks for {@code /vote} and
 * {@code /votes} as commands that show it ({@link #commands}).
 */
public final class CustomTextDocument {

    /** Lines per page when a section spans several, as Essentials shows them. */
    public static final int PAGE_SIZE = 9;

    private final List<String> index;
    private final Map<String, List<String>> sections;
    private final Map<String, String> names;
    private final Map<String, List<String>> commands;

    private CustomTextDocument(List<String> index, Map<String, List<String>> sections, Map<String, String> names,
                               Map<String, List<String>> commands) {
        this.index = index;
        this.sections = sections;
        this.names = names;
        this.commands = commands;
    }

    public static CustomTextDocument parse(List<String> lines) {
        List<String> index = new ArrayList<>();
        Map<String, List<String>> sections = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, List<String>> commands = new LinkedHashMap<>();
        List<String> current = index;
        for (String raw : lines) {
            String line = stripLineEnd(raw);
            if (line.startsWith("##")) {
                continue;
            }
            boolean command = line.startsWith("!#");
            if (command || line.startsWith("#")) {
                List<String> section = new ArrayList<>();
                String primary = null;
                List<String> labels = new ArrayList<>();
                for (String title : line.substring(command ? 2 : 1).split(",")) {
                    String key = title.trim().replace(' ', '_').toLowerCase(Locale.ROOT);
                    if (key.isEmpty()) {
                        continue;
                    }
                    if (primary == null) {
                        primary = key;
                    }
                    sections.putIfAbsent(key, section);
                    names.putIfAbsent(key, primary);
                    if (!labels.contains(key)) labels.add(key);
                }
                if (command && primary != null && !commands.containsKey(primary)) {
                    commands.put(primary, Collections.unmodifiableList(labels));
                }
                current = primary == null ? new ArrayList<>() : section;
                continue;
            }
            current.add(line);
        }
        return new CustomTextDocument(trimTrailingBlank(index), freeze(sections), Collections.unmodifiableMap(names),
                Collections.unmodifiableMap(commands));
    }

    /**
     * The sections declared with {@code !#}: for each, the labels asked for as commands, its own name
     * first ({@code !#vote,votes} gives {@code vote -> [vote, votes]}), in file order.
     */
    public Map<String, List<String>> commands() {
        return commands;
    }

    /** The lines before the first section. */
    public List<String> index() {
        return index;
    }

    public Optional<List<String>> section(String name) {
        return name == null ? Optional.empty() : Optional.ofNullable(sections.get(name.toLowerCase(Locale.ROOT)));
    }

    /** The first name a section was declared with, for {@code voting} its {@code vote}. */
    public Optional<String> primaryName(String name) {
        return name == null ? Optional.empty() : Optional.ofNullable(names.get(name.toLowerCase(Locale.ROOT)));
    }

    /** Every section name and alias, in file order, for tab completion. */
    public List<String> sectionNames() {
        return Collections.unmodifiableList(new ArrayList<>(sections.keySet()));
    }

    /** A page of lines; one page shows everything when it fits, as Essentials does. */
    public static final class Page {
        private final List<String> lines;
        private final int page;
        private final int pages;

        public Page(List<String> lines, int page, int pages) {
            this.lines = lines;
            this.page = page;
            this.pages = pages;
        }

        public List<String> lines() { return lines; }
        public int page() { return page; }
        public int pages() { return pages; }
    }

    public static Page page(List<String> lines, int requested) {
        int pages = Math.max(1, (lines.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(1, Math.min(requested, pages));
        int from = (page - 1) * PAGE_SIZE;
        return new Page(lines.subList(Math.min(from, lines.size()), Math.min(from + PAGE_SIZE, lines.size())), page, pages);
    }

    private static Map<String, List<String>> freeze(Map<String, List<String>> sections) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        Map<List<String>, List<String>> frozen = new java.util.IdentityHashMap<>();
        sections.forEach((key, value) -> out.put(key, frozen.computeIfAbsent(value, CustomTextDocument::trimTrailingBlank)));
        return Collections.unmodifiableMap(out);
    }

    private static List<String> trimTrailingBlank(List<String> lines) {
        int end = lines.size();
        while (end > 0 && lines.get(end - 1).codePoints().allMatch(Character::isWhitespace)) {
            end--;
        }
        return Collections.unmodifiableList(new ArrayList<>(lines.subList(0, end)));
    }

    private static String stripLineEnd(String raw) {
        if (raw == null) {
            return "";
        }
        int end = raw.length();
        while (end > 0 && (raw.charAt(end - 1) == '\r' || raw.charAt(end - 1) == '\n')) {
            end--;
        }
        return raw.substring(0, end);
    }
}
