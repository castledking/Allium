package codes.castled.servermanager.watch;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** A path is descriptive metadata only. No checkout or local filesystem access is required. */
record Watch(String id, String name, Source source, Source fork, String incorporated, String path, String commit,
             boolean dirty, String notes, List<String> review, List<String> patches, String versionFile, String version, long poll) {
    static final String SHA = "[0-9a-f]{40}";
    private static final String REPO = "[a-zA-Z0-9][a-zA-Z0-9-]{0,38}/[a-zA-Z0-9_.-]{1,100}";
    private static final String REF = "[a-zA-Z0-9_][a-zA-Z0-9_.+-]*(/[a-zA-Z0-9_][a-zA-Z0-9_.+-]*)*";

    record Source(String repo, String kind, String ref) {
        Source {
            if (!repo.matches(REPO) || repo.endsWith("/..") || repo.endsWith("/.")
                    || ref.length() > 180 || !ref.matches(REF) || ref.contains("..") || ref.endsWith(".")) {
                throw new IllegalArgumentException("Expected a GitHub owner/repository and a valid ref");
            }
        }
    }

    String identity() {
        return source + "/" + fork;
    }

    static Map<String, Watch> load(Path path) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(path.toFile());
        } catch (IOException | InvalidConfigurationException invalid) {
            throw new IllegalArgumentException("Cannot read watches.yml", invalid);
        }
        if (!(yaml.get("mcgit.watches") instanceof List<?> list) || list.size() > 48) {
            throw new IllegalArgumentException("watches.yml needs mcgit.watches as a list of up to 48 watches");
        }
        Map<String, Watch> watches = new LinkedHashMap<>();
        for (Object entry : list) {
            try {
                if (!(entry instanceof Map<?, ?> fields)) throw new IllegalArgumentException("Expected a watch mapping");
                Watch watch = parse(fields);
                if (watches.putIfAbsent(watch.id(), watch) != null) throw new IllegalArgumentException("Duplicate watch id");
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("watches.yml entry " + (watches.size() + 1) + " — " + invalid.getMessage(), invalid);
            }
        }
        return Collections.unmodifiableMap(watches);
    }

    private static Watch parse(Map<?, ?> fields) {
        String id = text(fields, "id", "").toLowerCase(Locale.ROOT);
        if (!id.matches("[a-z0-9][a-z0-9_-]{0,39}")) throw new IllegalArgumentException("Invalid watch id");
        if (!text(fields, "policy", "notify").equals("notify")) throw new IllegalArgumentException("Only notify is supported");
        if (!(fields.get("source") instanceof Map<?, ?> ref)) throw new IllegalArgumentException("Missing source");
        List<String> kinds = List.of("branch", "tag", "release").stream().filter(ref::containsKey).toList();
        if (kinds.size() != 1) throw new IllegalArgumentException("Choose one source branch, tag or release");
        String kind = kinds.get(0);
        Source source = new Source(text(ref, "repo", ""), kind, text(ref, kind, ""));
        if (kind.equals("release") && !source.ref().equals("latest")) throw new IllegalArgumentException("Use release: latest");

        Map<?, ?> local = Map.of();
        if (fields.get("local") instanceof Map<?, ?> l) local = l;
        else if (fields.containsKey("local")) throw new IllegalArgumentException("Invalid local mapping");
        String localKind = text(local, "kind", "snapshot");
        if (!Set.of("snapshot", "fork").contains(localKind)) throw new IllegalArgumentException("Use snapshot or fork");
        Source fork = localKind.equals("fork") ? new Source(text(local, "repo", ""), "branch", text(local, "branch", "")) : null;
        String base = text(fields, "incorporated", "").toLowerCase(Locale.ROOT);
        String commit = text(local, "commit", "").toLowerCase(Locale.ROOT);
        if (!base.isEmpty() && !base.matches(SHA)) throw new IllegalArgumentException("incorporated needs a full upstream SHA");
        if (!commit.isEmpty() && !commit.matches("[0-9a-f]{7,40}")) throw new IllegalArgumentException("Invalid local.commit");
        if (local.containsKey("dirty") && !(local.get("dirty") instanceof Boolean)) throw new IllegalArgumentException("Invalid local.dirty");
        String file = text(fields, "version-file", "");
        String version = text(fields, "version-at-base", "");
        if (file.isEmpty() != version.isEmpty() || (!file.isEmpty() && fork != null)) {
            throw new IllegalArgumentException("Use version-file and version-at-base together for a snapshot");
        }
        return new Watch(id, text(fields, "name", id), source, fork, base, text(local, "path", ""), commit,
                Boolean.TRUE.equals(local.get("dirty")), text(fields, "notes", ""), strings(fields, "review"), strings(fields, "patches"),
                file, version, interval(text(fields, "poll", "6h")));
    }

    private static String text(Map<?, ?> map, String key, String fallback) {
        if (!map.containsKey(key)) return fallback;
        if (map.get(key) instanceof String value && safe(value)) return value.trim();
        throw new IllegalArgumentException("Expected text for " + key + " (quote numbers)");
    }

    private static boolean safe(String value) {
        return !value.isBlank() && value.length() <= 200 && !value.contains("://")
                && value.codePoints().noneMatch(c -> Character.isISOControl(c) || c == '§'
                || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.LINE_SEPARATOR
                || Character.getType(c) == Character.PARAGRAPH_SEPARATOR);
    }

    private static List<String> strings(Map<?, ?> map, String key) {
        if (!map.containsKey(key)) return List.of();
        if (!(map.get(key) instanceof List<?> list) || list.size() > 32
                || list.stream().anyMatch(item -> !(item instanceof String s) || !safe(s))) {
            throw new IllegalArgumentException("Invalid list for " + key);
        }
        return list.stream().map(Object::toString).toList();
    }

    private static long interval(String period) {
        if (period.matches("[0-9]{1,5}[mhd]")) {
            int amount = Integer.parseInt(period.substring(0, period.length() - 1));
            long millis = switch (period.charAt(period.length() - 1)) {
                case 'm' -> TimeUnit.MINUTES.toMillis(amount);
                case 'h' -> TimeUnit.HOURS.toMillis(amount);
                default -> TimeUnit.DAYS.toMillis(amount);
            };
            if (millis >= 900_000L && millis <= 604_800_000L) return millis;
        }
        throw new IllegalArgumentException("poll must be 15m to 7d");
    }
}
