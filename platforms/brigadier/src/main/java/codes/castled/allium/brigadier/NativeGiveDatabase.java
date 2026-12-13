package codes.castled.allium.brigadier;

import codes.castled.allium.item.spec.GiveItemPolicy;
import codes.castled.allium.item.spec.ItemAliases;
import codes.castled.allium.item.spec.ItemSpecParser;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeYaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.GZIPInputStream;

/** One immutable item catalog per config revision, shared by the two native give commands. */
final class NativeGiveDatabase {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final Map<String, String> RENAMED = Map.of(
            "grass", "short_grass", "short_grass", "grass",
            "scute", "turtle_scute", "turtle_scute", "scute",
            "chain", "iron_chain", "iron_chain", "chain");

    record Catalog(ItemAliases aliases, NavigableSet<String> names, GiveItemPolicy policy,
                   ItemSpecParser parser, String overflow) {}

    private final NativeConfig config;
    private final Set<String> ids;
    private NativeYaml revision;
    private Catalog catalog;
    private String failure;

    NativeGiveDatabase(NativeConfig config, Collection<String> ids) {
        this.config = config;
        this.ids = Set.copyOf(ids);
        refresh();
    }

    synchronized Catalog current() {
        if (config.raw() != revision) refresh();
        if (failure != null) throw new IllegalArgumentException(failure);
        return catalog;
    }

    private void refresh() {
        revision = config.raw();
        try {
            String prefix = "items.give.policy.";
            if (revision.contains("items.give.policy") || revision.getString(prefix + "deny", null) != null
                    || revision.getString(prefix + "allow", null) != null) {
                throw new IllegalArgumentException("items.give.policy must be a section with allow and deny lists");
            }
            GiveItemPolicy policy = new GiveItemPolicy(
                    GiveItemPolicy.Mode.parse(revision.getString(prefix + "mode", "denylist")),
                    revision.getStringList(prefix + "deny"), revision.getStringList(prefix + "allow"),
                    revision.getBoolean(prefix + "permission-based-spawn", false));
            Map<String, String> mappings = load(config.dataDirectory().resolve("itemdb.yml"));
            ItemAliases aliases = new ItemAliases(mappings, this::vanilla, this::adapt);
            var parser = new ItemSpecParser(revision.getBoolean("items.give.legacy-semicolon-syntax", false));
            var names = new TreeSet<String>();
            for (String id : ids) {
                if (!id.equals("minecraft:air")) names.add(id.startsWith("minecraft:") ? id.substring(10) : id);
            }
            mappings.forEach((name, value) -> {
                if (ItemAliases.numeric(name)) return;
                if (value.contains(",")) {
                    try {
                        if (aliases.expand(parser.parse(name)).stream()
                                .allMatch(item -> ids.contains(item.reference().key().asString()))) names.add(name);
                    } catch (IllegalArgumentException invalid) {
                        // A bad entry is diagnosed when requested and omitted from tab completion.
                    }
                } else if (vanilla(adapt(value))) names.add(name);
            });
            catalog = new Catalog(aliases, Collections.unmodifiableNavigableSet(names), policy, parser,
                    revision.getString("items.give.overflow", "drop"));
            failure = null;
        } catch (IOException | IllegalArgumentException invalid) {
            // Never run with a different policy than the one the administrator just configured.
            failure = "Cannot load itemdb.yml or items.give settings: " + invalid.getMessage();
            System.err.println("[Allium] " + failure);
        }
    }

    private boolean vanilla(String name) {
        return ids.contains("minecraft:" + name.toLowerCase(Locale.ROOT));
    }

    private String adapt(String value) {
        String other = RENAMED.get(value.toLowerCase(Locale.ROOT));
        return other != null && !vanilla(value) && vanilla(other) ? other : value;
    }

    private static Map<String, String> load(Path file) throws IOException {
        ClassLoader loader = NativeGiveDatabase.class.getClassLoader();
        InputStream resource = loader.getResourceAsStream("allium-defaults/itemdb.yml.gz");
        if (resource == null) resource = loader.getResourceAsStream("itemdb.yml.gz");
        if (resource == null) throw new IOException("missing bundled itemdb.yml.gz");
        byte[] defaults;
        try (InputStream input = resource; var gzip = new GZIPInputStream(input)) {
            defaults = gzip.readNBytes(MAX_BYTES + 1);
        }
        if (defaults.length > MAX_BYTES) throw new IOException("bundled item database too large");
        var values = new HashMap<String, String>();
        read(defaults, values);
        if (!Files.exists(file)) {
            Files.createDirectories(file.getParent());
            Files.write(file, defaults, StandardOpenOption.CREATE_NEW);
        } else {
            if (Files.size(file) > MAX_BYTES) throw new IOException("item database too large");
            byte[] custom = Files.readAllBytes(file);
            if (!Arrays.equals(defaults, custom)) read(custom, values);
        }
        return values;
    }

    private static void read(byte[] bytes, Map<String, String> values) throws IOException {
        var yaml = NativeYaml.parse(new String(bytes, StandardCharsets.UTF_8).lines().toList());
        for (String group : List.of("aliases", "legacy-ids")) {
            var section = yaml.root().section(group);
            if (section == null) continue;
            for (String name : section.keys()) {
                String value = section.getString(name, null);
                if (value == null || value.length() > 4096) throw new IOException("invalid item alias " + name);
                values.put(name.toLowerCase(Locale.ROOT), value);
                if (values.size() > 100000) throw new IOException("too many item aliases");
            }
        }
    }
}
