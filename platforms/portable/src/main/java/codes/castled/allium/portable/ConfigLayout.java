package codes.castled.allium.portable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which top-level settings live in their own file under {@code modules/} (since Allium 1.1) rather than
 * in {@code config.yml}: chat, moderation and the creative manager. Every platform reads them as if
 * they were still part of {@code config.yml}, and moves them out of an older {@code config.yml} once,
 * by cutting each top-level block (with the comment lines directly above it) out of the text, so the
 * operator's values and comments move unchanged.
 */
public final class ConfigLayout {

    public static final String FOLDER = "modules";
    /** A copy of config.yml from before the move, kept once. */
    public static final String BACKUP = "config.yml.before-modules";

    private static final Pattern TOP_KEY = Pattern.compile("^([A-Za-z0-9_][A-Za-z0-9_-]*):");
    private static final Map<String, List<String>> FILES;
    private static final Map<String, String> POINTERS;

    static {
        Map<String, List<String>> files = new LinkedHashMap<String, List<String>>();
        files.put("chat.yml", Collections.unmodifiableList(java.util.Arrays.asList(
                "enable-chat-formatting", "chat-format", "chat-hover", "join-and-quit-messages", "chat", "messaging")));
        files.put("moderation.yml", Collections.unmodifiableList(java.util.Arrays.asList("moderation", "discord")));
        files.put("creativemanager.yml", Collections.unmodifiableList(java.util.Arrays.asList("creative-manager")));
        FILES = Collections.unmodifiableMap(files);
        Map<String, String> pointers = new LinkedHashMap<String, String>();
        pointers.put("chat.yml", "# Chat (formats, channels, mentions, [item], the filter, join and quit lines) is in modules/chat.yml.");
        pointers.put("moderation.yml", "# Moderation and its Discord feeds are in modules/moderation.yml.");
        pointers.put("creativemanager.yml", "# The creative manager (modules.creative) is in modules/creativemanager.yml.");
        POINTERS = Collections.unmodifiableMap(pointers);
    }

    private ConfigLayout() {
    }

    /** The module files, in order: {@code chat.yml}, {@code moderation.yml}, {@code creativemanager.yml}. */
    public static List<String> files() {
        return new ArrayList<String>(FILES.keySet());
    }

    /** The top-level keys {@code file} holds. */
    public static List<String> sections(String file) {
        List<String> keys = FILES.get(file);
        return keys == null ? Collections.<String>emptyList() : keys;
    }

    /** Every top-level key that lives in a module file. */
    public static List<String> allSections() {
        List<String> all = new ArrayList<String>();
        for (List<String> keys : FILES.values()) all.addAll(keys);
        return all;
    }

    /** The module file that holds top-level key {@code key}, or null when it stays in config.yml. */
    public static String fileOf(String key) {
        for (Map.Entry<String, List<String>> entry : FILES.entrySet()) {
            if (entry.getValue().contains(key)) return entry.getKey();
        }
        return null;
    }

    /** {@code modules/<file>}, relative to Allium's data folder (and the bundled resource name). */
    public static String path(String file) {
        return FOLDER + "/" + file;
    }

    /** What {@link #carve} cut out of a config.yml. */
    public static final class Carved {
        /** config.yml without the moved blocks, with a pointer comment where each file's first block was. */
        public final List<String> remaining;
        /** Per module file, the moved blocks' lines in the order they appeared. */
        public final Map<String, List<String>> blocks;
        /** Per module file, the top-level keys that moved. */
        public final Map<String, List<String>> keys;

        Carved(List<String> remaining, Map<String, List<String>> blocks, Map<String, List<String>> keys) {
            this.remaining = remaining;
            this.blocks = blocks;
            this.keys = keys;
        }

        public boolean isEmpty() {
            return keys.isEmpty();
        }
    }

    /**
     * Cuts the module files' top-level blocks out of {@code lines} (a config.yml), each with the
     * comment lines directly above it. Only files in {@code only} are cut (all when null).
     */
    public static Carved carve(List<String> lines, java.util.Collection<String> only) {
        List<Integer> keyLines = new ArrayList<Integer>();
        for (int i = 0; i < lines.size(); i++) {
            if (TOP_KEY.matcher(lines.get(i)).find()) keyLines.add(i);
        }
        List<Integer> starts = new ArrayList<Integer>();
        for (int line : keyLines) {
            int start = line;
            while (start > 0 && lines.get(start - 1).startsWith("#")) start--;
            starts.add(start);
        }
        List<String> remaining = new ArrayList<String>();
        Map<String, List<String>> blocks = new LinkedHashMap<String, List<String>>();
        Map<String, List<String>> keys = new LinkedHashMap<String, List<String>>();
        int head = starts.isEmpty() ? lines.size() : starts.get(0);
        remaining.addAll(lines.subList(0, head));
        for (int n = 0; n < keyLines.size(); n++) {
            int start = starts.get(n);
            int end = n + 1 < starts.size() ? starts.get(n + 1) : lines.size();
            List<String> block = new ArrayList<String>(lines.subList(start, end));
            Matcher key = TOP_KEY.matcher(lines.get(keyLines.get(n)));
            String name = key.find() ? key.group(1) : "";
            String file = fileOf(name);
            if (file == null || (only != null && !only.contains(file))) {
                remaining.addAll(block);
                continue;
            }
            boolean trailingBlank = !block.isEmpty() && block.get(block.size() - 1).trim().isEmpty();
            while (!block.isEmpty() && block.get(block.size() - 1).trim().isEmpty()) block.remove(block.size() - 1);
            if (!keys.containsKey(file)) {
                remaining.add(POINTERS.get(file));
                if (trailingBlank) remaining.add("");
                blocks.put(file, new ArrayList<String>());
                keys.put(file, new ArrayList<String>());
            }
            List<String> moved = blocks.get(file);
            if (!moved.isEmpty()) moved.add("");
            moved.addAll(block);
            keys.get(file).add(name);
        }
        return new Carved(remaining, blocks, keys);
    }

    /** The leading comment lines of a bundled module file: its header. */
    public static List<String> header(List<String> bundled) {
        List<String> header = new ArrayList<String>();
        for (String line : bundled) {
            if (!line.startsWith("#")) break;
            header.add(line);
        }
        return header;
    }

    /** A new module file: {@code header}, a blank line, then {@code blocks}. */
    public static List<String> moduleText(List<String> header, List<String> blocks) {
        List<String> out = new ArrayList<String>(header);
        if (!header.isEmpty()) out.add("");
        out.addAll(blocks);
        return out;
    }

    /** Reads YAML text into its top-level values (sections as maps), to check a move changed nothing. */
    public interface Parser {
        Map<String, Object> parse(List<String> lines) throws Exception;
    }

    /** What {@link #migrate} did. */
    public static final class Migration {
        /** Per module file, the top-level keys moved into it. */
        public final Map<String, List<String>> moved;
        /** Module files whose settings stay in config.yml because they could not be moved. */
        public final Set<String> skipped;

        Migration(Map<String, List<String>> moved, Set<String> skipped) {
            this.moved = moved;
            this.skipped = skipped;
        }
    }

    /**
     * Moves the module files' sections out of {@code folder/config.yml} into {@code modules/<file>}
     * (with {@code bundled}'s header), cutting the text so values and comments move unchanged. A
     * module file that already exists is left alone, with a warning that config.yml's copy is not
     * read. Nothing is written unless {@code parser} reads the result back as exactly what
     * config.yml had; otherwise those files are {@link Migration#skipped}. config.yml is copied to
     * {@link #BACKUP} first.
     */
    public static Migration migrate(Path folder, Function<String, List<String>> bundled, Parser parser,
                                    Consumer<String> info, Consumer<String> warn) throws IOException {
        Path config = folder.resolve("config.yml");
        Set<String> skipped = new LinkedHashSet<String>();
        Map<String, List<String>> none = Collections.emptyMap();
        if (!Files.isRegularFile(config)) return new Migration(none, skipped);
        List<String> lines = Files.readAllLines(config, StandardCharsets.UTF_8);
        Map<String, Object> before;
        try {
            before = parser.parse(lines);
        } catch (Exception unreadable) {
            skipped.addAll(FILES.keySet());
            warn.accept("config.yml could not be read, so its chat, moderation and creative manager settings were not"
                    + " moved to modules/: " + firstLine(unreadable));
            return new Migration(none, skipped);
        }
        List<String> files = new ArrayList<String>();
        for (String file : FILES.keySet()) {
            List<String> present = new ArrayList<String>();
            for (String key : sections(file)) if (before.containsKey(key)) present.add(key);
            if (present.isEmpty()) continue;
            if (Files.exists(folder.resolve(FOLDER).resolve(file))) {
                warn.accept("config.yml still has " + join(present) + ", which Allium now reads from " + path(file)
                        + "; remove " + (present.size() == 1 ? "it" : "them") + " from config.yml.");
                continue;
            }
            files.add(file);
        }
        if (files.isEmpty()) return new Migration(none, skipped);

        Carved carved = carve(lines, files);
        Map<String, List<String>> texts = new LinkedHashMap<String, List<String>>();
        String problem = null;
        try {
            Map<String, Object> after = parser.parse(carved.remaining);
            for (Map.Entry<String, Object> entry : before.entrySet()) {
                String file = fileOf(entry.getKey());
                if (file != null && carved.keys.containsKey(file)) {
                    if (after.containsKey(entry.getKey())) problem = entry.getKey() + " is still in config.yml after the move";
                } else if (!equal(entry.getValue(), after.get(entry.getKey()))) {
                    problem = entry.getKey() + " would change";
                }
            }
            for (String file : carved.keys.keySet()) {
                List<String> text = moduleText(header(bundled.apply(path(file))), carved.blocks.get(file));
                Map<String, Object> module = parser.parse(text);
                for (String key : sections(file)) {
                    if (!equal(before.get(key), module.get(key))) problem = key + " would change";
                }
                texts.put(file, text);
            }
        } catch (Exception unreadable) {
            problem = firstLine(unreadable);
        }
        if (problem != null) {
            skipped.addAll(files);
            warn.accept("Could not move " + join(files) + " settings out of config.yml safely (" + problem
                    + "), so they stay in config.yml.");
            return new Migration(none, skipped);
        }

        Path backup = folder.resolve(BACKUP);
        if (!Files.exists(backup)) Files.copy(config, backup, StandardCopyOption.COPY_ATTRIBUTES);
        Files.createDirectories(folder.resolve(FOLDER));
        for (Map.Entry<String, List<String>> entry : texts.entrySet()) {
            writeLines(folder.resolve(FOLDER).resolve(entry.getKey()), entry.getValue());
        }
        writeLines(config, carved.remaining);
        List<String> moved = new ArrayList<String>();
        for (Map.Entry<String, List<String>> entry : carved.keys.entrySet()) {
            moved.add(join(entry.getValue()) + " to " + path(entry.getKey()));
        }
        info.accept("Moved " + String.join("; ", moved) + ". The previous config.yml is " + BACKUP + ".");
        return new Migration(carved.keys, skipped);
    }

    private static boolean equal(Object a, Object b) {
        return a == null ? b == null : a.equals(b);
    }

    private static String join(List<String> parts) {
        return String.join(", ", parts);
    }

    private static String firstLine(Exception failure) {
        String message = failure.getMessage();
        if (message == null || message.trim().isEmpty()) return failure.getClass().getSimpleName();
        for (String line : message.split("\n")) {
            if (!line.trim().isEmpty()) return line.trim();
        }
        return message;
    }

    /** Writes {@code lines} to {@code file} through a temporary file, replacing it at once. */
    public static void writeLines(Path file, List<String> lines) throws IOException {
        Path temp = Files.createTempFile(file.getParent(), ".allium-yaml-", ".tmp");
        try {
            StringBuilder text = new StringBuilder();
            for (String line : lines) text.append(line).append('\n');
            Files.write(temp, text.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
