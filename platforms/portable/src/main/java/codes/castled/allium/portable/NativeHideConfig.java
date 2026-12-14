package codes.castled.allium.portable;

import codes.castled.allium.hide.HidePolicyEngine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * {@code plugins/Allium/modules/hide.yml} on Fabric and NeoForge: the same file, keys and validation as the
 * Paper plugin, read into an immutable snapshot. The static edit methods return the file's new
 * lines with one section rewritten and everything else (comments included) kept, so
 * {@code /allium hide} edits leave the file readable by every platform.
 */
public final class NativeHideConfig {
    public static final String FILE = "hide.yml";
    private static final List<String> FLAGS = Arrays.asList("enabled", "use-allium-permission-resolver",
            "block-namespaced-commands-for-ops", "hide-namespaced-commands-for-ops", "remove-unsafe-commands",
            "filter-command-suggestions", "cancel-bare-slash-request", "cancel-unknown-suggestion-responses");
    private static final Set<String> TRUE = new LinkedHashSet<String>(Arrays.asList("true", "yes", "on"));
    private static final Set<String> FALSE = new LinkedHashSet<String>(Arrays.asList("false", "no", "off"));

    public final boolean enabled;
    public final boolean useResolver;
    public final boolean blockNamespacedForBypass;
    public final boolean hideNamespacedForBypass;
    public final boolean removeUnsafe;
    public final Set<String> unsafe;
    public final boolean filterSuggestions;
    public final Set<String> namespacedAllow;
    public final List<String> suggestionPrefixes;
    public final HidePolicyEngine policy;
    /** Command label to the permission a player needs for it, from {@code permission-overrides}. */
    public final Map<String, String> overrides;

    private NativeHideConfig(boolean enabled, boolean useResolver, boolean blockNamespacedForBypass,
                             boolean hideNamespacedForBypass, boolean removeUnsafe, Set<String> unsafe,
                             boolean filterSuggestions, Set<String> namespacedAllow, List<String> suggestionPrefixes,
                             HidePolicyEngine policy, Map<String, String> overrides) {
        this.enabled = enabled;
        this.useResolver = useResolver;
        this.blockNamespacedForBypass = blockNamespacedForBypass;
        this.hideNamespacedForBypass = hideNamespacedForBypass;
        this.removeUnsafe = removeUnsafe;
        this.unsafe = unsafe;
        this.filterSuggestions = filterSuggestions;
        this.namespacedAllow = namespacedAllow;
        this.suggestionPrefixes = suggestionPrefixes;
        this.policy = policy;
        this.overrides = overrides;
    }

    /** Hiding off: what a server without hide.yml gets. */
    public static NativeHideConfig disabled() {
        return new NativeHideConfig(false, true, false, false, true, Collections.<String>emptySet(), true,
                Collections.<String>emptySet(), Collections.<String>emptyList(),
                new HidePolicyEngine(Collections.<HidePolicyEngine.Definition>emptyList()),
                Collections.<String, String>emptyMap());
    }

    /**
     * What an unreadable hide.yml gives, as on Paper: hiding on with an empty {@code default}
     * whitelist, so only bypass holders keep their commands until a valid reload.
     */
    public static NativeHideConfig failClosed() {
        List<String> none = Collections.emptyList();
        HidePolicyEngine policy = new HidePolicyEngine(Collections.singletonList(
                new HidePolicyEngine.Definition("default", true, none, none, none, none)));
        return new NativeHideConfig(true, true, false, false, true, Collections.<String>emptySet(), true,
                Collections.<String>emptySet(), Collections.<String>emptyList(), policy,
                Collections.<String, String>emptyMap());
    }

    public static NativeHideConfig load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) return disabled();
        if (Files.size(file) > 1_048_576L) throw new IOException("hide.yml exceeds 1 MiB");
        return read(Files.readAllLines(file, StandardCharsets.UTF_8));
    }

    /** Reads and validates the file; IllegalArgumentException names the first problem. */
    public static NativeHideConfig read(List<String> lines) {
        NativeYaml yaml = NativeYaml.parse(lines);
        NativeYaml.Section root = yaml.root();
        for (String section : Arrays.asList("settings", "groups")) {
            if (root.contains(section) && root.section(section) == null) {
                throw new IllegalArgumentException("hide " + section + " must be a section");
            }
        }
        NativeYaml.Section settings = root.section("settings");
        if (settings == null) settings = NativeYaml.parse(Collections.<String>emptyList()).root();
        for (String flag : FLAGS) {
            if (settings.contains(flag) && bool(settings.getString(flag, null)) == null) {
                throw new IllegalArgumentException("hide flag must be boolean: " + flag);
            }
        }
        String hint = settings.getString("unknown-command-completion-help-message", "");
        if (hint.length() > 4096) throw new IllegalArgumentException("invalid command hint");

        List<HidePolicyEngine.Definition> definitions = new ArrayList<HidePolicyEngine.Definition>();
        NativeYaml.Section groups = root.section("groups");
        if (groups != null) {
            for (String name : groups.keys()) {
                NativeYaml.Section group = groups.section(name);
                if (group == null) throw new IllegalArgumentException("hide group must be a section");
                if (group.contains("whitelist") && bool(group.getString("whitelist", null)) == null) {
                    throw new IllegalArgumentException("hide whitelist must be boolean");
                }
                NativeYaml.Section inherits = group.section("inherits");
                definitions.add(new HidePolicyEngine.Definition(name, flag(group, "whitelist", true),
                        strings(group, "commands"), strings(group, "tabcompletes"),
                        inherits == null ? Collections.<String>emptyList() : strings(inherits, "commands"),
                        inherits == null ? Collections.<String>emptyList() : strings(inherits, "tabcompletes")));
            }
        }
        return new NativeHideConfig(flag(settings, "enabled", false), flag(settings, "use-allium-permission-resolver", true),
                flag(settings, "block-namespaced-commands-for-ops", false),
                flag(settings, "hide-namespaced-commands-for-ops", false),
                flag(settings, "remove-unsafe-commands", true), normalized(settings, "unsafe-commands-list"),
                flag(settings, "filter-command-suggestions", true),
                normalized(settings, "allow-namespaced-suggestions"),
                Collections.unmodifiableList(new ArrayList<String>(normalized(settings, "command-suggestion-filters"))),
                new HidePolicyEngine(definitions), readOverrides(lines));
    }

    /**
     * Whether a player may see the namespaced root {@code label} ({@code allium:tpa}). Plain labels
     * always pass; bypass holders see namespaced ones unless either {@code ...-for-ops} setting is on.
     */
    public boolean namespacedVisible(String label, boolean bypass) {
        String root = HidePolicyEngine.rootOfPath(label);
        if (!root.contains(":")) return true;
        if (bypass) return !hideNamespacedForBypass && !blockNamespacedForBypass;
        for (String rule : namespacedAllow) {
            if (rule.equalsIgnoreCase(root)) return true;
            if (rule.endsWith(":*") && root.startsWith(rule.substring(0, rule.length() - 1))) return true;
        }
        return false;
    }

    public List<String> groupNames() {
        return new ArrayList<String>(policy.groupNames());
    }

    // -- Edits. Each returns the new file lines, or throws IllegalArgumentException. --

    public static List<String> setEnabled(List<String> lines, boolean enabled) {
        NativeYaml.Section settings = NativeYaml.parse(lines).root().section("settings");
        Map<String, Object> map = settings == null ? new LinkedHashMap<String, Object>() : settings.toMap();
        map.put("enabled", enabled);
        return NativeYaml.replaceTopLevel(lines, "settings", booleans(map, FLAGS));
    }

    public static List<String> createGroup(List<String> lines, String name, boolean whitelist) {
        String key = groupName(name);
        Map<String, Object> groups = groups(lines);
        for (String existing : groups.keySet()) {
            if (existing.equalsIgnoreCase(key)) throw new IllegalArgumentException("group exists");
        }
        Map<String, Object> group = new LinkedHashMap<String, Object>();
        group.put("whitelist", whitelist);
        group.put("commands", new ArrayList<String>());
        group.put("tabcompletes", new ArrayList<String>(Collections.singletonList("^")));
        groups.put(key, group);
        return writeGroups(lines, groups);
    }

    public static List<String> removeGroup(List<String> lines, String name) {
        String key = groupName(name);
        Map<String, Object> groups = groups(lines);
        if (!groups.keySet().removeIf(key::equalsIgnoreCase)) throw new IllegalArgumentException("unknown group");
        for (Object group : groups.values()) {
            if (!(group instanceof Map)) continue;
            Object inherits = ((Map<?, ?>) group).get("inherits");
            if (!(inherits instanceof Map)) continue;
            for (String scope : Arrays.asList("commands", "tabcompletes")) {
                Object parents = ((Map<?, ?>) inherits).get(scope);
                if (parents instanceof List) {
                    ((List<?>) parents).removeIf(parent -> parent instanceof String && key.equalsIgnoreCase((String) parent));
                }
            }
        }
        return writeGroups(lines, groups);
    }

    public static List<String> setWhitelist(List<String> lines, String name, boolean whitelist) {
        Map<String, Object> groups = groups(lines);
        group(groups, name).put("whitelist", whitelist);
        return writeGroups(lines, groups);
    }

    /** Sets {@code inherits.<scope>} ({@code commands} or {@code tabcompletes}) of a group. */
    public static List<String> setInherits(List<String> lines, String name, String scope, List<String> parents) {
        if (!"commands".equals(scope) && !"tabcompletes".equals(scope)) throw new IllegalArgumentException("scope");
        Map<String, Object> groups = groups(lines);
        Map<String, Object> group = group(groups, name);
        inherits(group).put(scope, new ArrayList<String>(parents));
        return writeGroups(lines, groups);
    }

    public static List<String> addParent(List<String> lines, String name, String parent) {
        String key = groupName(parent);
        Map<String, Object> groups = groups(lines);
        group(groups, key);
        Map<String, Object> existing = inherits(group(groups, name));
        for (String scope : Arrays.asList("commands", "tabcompletes")) {
            Object raw = existing.get(scope);
            List<Object> parents = raw instanceof List ? new ArrayList<Object>((List<?>) raw) : new ArrayList<Object>();
            if (parents.stream().noneMatch(value -> value instanceof String && key.equalsIgnoreCase((String) value))) {
                parents.add(key);
                existing.put(scope, parents);
            }
        }
        return writeGroups(lines, groups);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> inherits(Map<String, Object> group) {
        Object current = group.get("inherits");
        if (current instanceof Map) return (Map<String, Object>) current;
        Map<String, Object> replacement = new LinkedHashMap<String, Object>();
        group.put("inherits", replacement);
        return replacement;
    }

    /** Adds or removes rules in a group's {@code scopes} ({@code commands}, {@code tabcompletes}). */
    public static List<String> changeRules(List<String> lines, String name, Collection<String> scopes,
                                           List<String> rules, boolean add) {
        return changeRules(lines, name, scopes, rules, add, false).lines;
    }

    public static final class EditResult {
        public final List<String> lines;
        public final boolean followsCommands;

        public EditResult(List<String> lines, boolean followsCommands) {
            this.lines = lines;
            this.followsCommands = followsCommands;
        }
    }

    public static EditResult changeRules(List<String> lines, String name, Collection<String> scopes,
                                         List<String> rules, boolean add, boolean defaultScope) {
        Map<String, Object> groups = groups(lines);
        Map<String, Object> group = group(groups, name);
        Object tabs = group.get("tabcompletes");
        boolean follows = add && defaultScope && tabs instanceof List
                && HidePolicyEngine.tabFollowsCommands((List<?>) tabs);
        List<String> written = new ArrayList<String>();
        // A WorldEdit-style rule (/wand after the dispatch slash) keeps its own slash in the file.
        for (String rule : rules) written.add(rule.startsWith("/") ? "/" + rule : rule);
        for (String scope : follows ? Collections.singletonList("commands") : scopes) {
            Object current = group.get(scope);
            LinkedHashSet<String> values = new LinkedHashSet<String>();
            if (current instanceof List) for (Object value : (List<?>) current) values.add(String.valueOf(value));
            if (add) {
                values.addAll(written);
            } else {
                values.removeAll(written);
                values.removeAll(rules);
            }
            group.put(scope, new ArrayList<String>(values));
        }
        return new EditResult(writeGroups(lines, groups), follows);
    }

    public static List<String> setOverride(List<String> lines, String command, String permission) {
        String label = overrideLabel(command);
        if (!permission.matches("[A-Za-z0-9_.*:-]{1,256}")) throw new IllegalArgumentException("invalid permission");
        Map<String, String> overrides = new LinkedHashMap<String, String>(readOverrides(lines));
        overrides.remove(label);
        overrides.put(label, permission);
        return writeOverrides(lines, overrides);
    }

    public static List<String> removeOverride(List<String> lines, String command) {
        Map<String, String> overrides = new LinkedHashMap<String, String>(readOverrides(lines));
        overrides.remove(overrideLabel(command));
        return writeOverrides(lines, overrides);
    }

    // -- Helpers --

    private static String overrideLabel(String command) {
        String label = HidePolicyEngine.root(command);
        if (!label.matches("[a-z0-9_/:?.-]{1,128}")) throw new IllegalArgumentException("invalid command");
        return label;
    }

    private static String groupName(String name) {
        String key = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (!key.matches("[a-z0-9_-]{1,64}")) throw new IllegalArgumentException("group name");
        return key;
    }

    private static Map<String, Object> groups(List<String> lines) {
        NativeYaml.Section groups = NativeYaml.parse(lines).root().section("groups");
        return groups == null ? new LinkedHashMap<String, Object>() : groups.toMap();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> group(Map<String, Object> groups, String name) {
        String wanted = groupName(name);
        for (Map.Entry<String, Object> entry : groups.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(wanted) && entry.getValue() instanceof Map) {
                return (Map<String, Object>) entry.getValue();
            }
        }
        throw new IllegalArgumentException("unknown group");
    }

    @SuppressWarnings("unchecked")
    private static List<String> writeGroups(List<String> lines, Map<String, Object> groups) {
        for (Object group : groups.values()) {
            if (group instanceof Map) booleans((Map<String, Object>) group, Collections.singletonList("whitelist"));
        }
        return NativeYaml.replaceTopLevel(lines, "groups", groups);
    }

    /** Turns "true"/"false" strings back into booleans, so the file keeps real YAML booleans. */
    private static Map<String, Object> booleans(Map<String, Object> map, List<String> keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value instanceof String && bool((String) value) != null) map.put(key, bool((String) value));
        }
        return map;
    }

    private static List<String> writeOverrides(List<String> lines, Map<String, String> overrides) {
        List<String> section = new ArrayList<String>();
        if (overrides.isEmpty()) {
            section.add("permission-overrides: []");
        } else {
            section.add("permission-overrides:");
            for (Map.Entry<String, String> entry : overrides.entrySet()) {
                section.add("- command: " + NativeYaml.quote(entry.getKey()));
                section.add("  permission: " + NativeYaml.quote(entry.getValue()));
            }
        }
        return NativeYaml.replaceTopLevelLines(lines, "permission-overrides", section);
    }

    /**
     * {@code permission-overrides}: a list of {@code command}/{@code permission} pairs, written either
     * as block mappings or as inline {@code {command: x, permission: y}} items.
     */
    static Map<String, String> readOverrides(List<String> lines) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        boolean inside = false;
        String command = null;
        String permission = null;
        for (String raw : lines) {
            String trimmed = raw.trim();
            boolean topLevel = !raw.isEmpty() && !Character.isWhitespace(raw.charAt(0)) && raw.charAt(0) != '#'
                    && raw.charAt(0) != '-';
            if (topLevel) {
                if (inside) break;
                if (trimmed.startsWith("permission-overrides:")) {
                    inside = true;
                    String rest = trimmed.substring("permission-overrides:".length()).trim();
                    if (rest.startsWith("[") && !rest.equals("[]")) {
                        throw new IllegalArgumentException("write permission-overrides as a block list");
                    }
                }
                continue;
            }
            if (!inside || trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            if (trimmed.startsWith("-")) {
                put(out, command, permission);
                command = null;
                permission = null;
                trimmed = trimmed.substring(1).trim();
                if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                    for (String pair : trimmed.substring(1, trimmed.length() - 1).split(",")) {
                        int colon = pair.indexOf(':');
                        if (colon <= 0) continue;
                        String key = pair.substring(0, colon).trim();
                        String value = unquote(pair.substring(colon + 1).trim());
                        if ("command".equals(key)) command = value;
                        else if ("permission".equals(key)) permission = value;
                    }
                    continue;
                }
            }
            int colon = trimmed.indexOf(':');
            if (colon <= 0) continue;
            String key = trimmed.substring(0, colon).trim();
            String value = unquote(trimmed.substring(colon + 1).trim());
            if ("command".equals(key)) command = value;
            else if ("permission".equals(key)) permission = value;
        }
        put(out, command, permission);
        return Collections.unmodifiableMap(out);
    }

    private static void put(Map<String, String> out, String command, String permission) {
        if (command == null && permission == null) return;
        String label = command == null ? "" : command.toLowerCase(Locale.ROOT);
        String node = permission == null ? "" : permission;
        if (!label.matches("[a-z0-9_/:?.-]{1,128}") || !node.matches("[A-Za-z0-9_.*:-]{1,256}")) {
            throw new IllegalArgumentException("invalid hide permission override");
        }
        if (out.put(label, node) != null) throw new IllegalArgumentException("duplicate hide permission override");
    }

    private static String unquote(String value) {
        String v = value.trim();
        if (v.length() >= 2 && (v.charAt(0) == '\'' && v.charAt(v.length() - 1) == '\''
                || v.charAt(0) == '"' && v.charAt(v.length() - 1) == '"')) {
            return v.substring(1, v.length() - 1).replace("''", "'");
        }
        return v;
    }

    private static Boolean bool(String raw) {
        if (raw == null) return null;
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (TRUE.contains(value)) return Boolean.TRUE;
        if (FALSE.contains(value)) return Boolean.FALSE;
        return null;
    }

    private static boolean flag(NativeYaml.Section section, String key, boolean fallback) {
        Boolean value = bool(section.getString(key, null));
        return value == null ? fallback : value;
    }

    private static List<String> strings(NativeYaml.Section section, String key) {
        if (!section.contains(key)) return Collections.emptyList();
        if (section.isScalar(key) || section.section(key) != null && !section.section(key).keys().isEmpty()) {
            throw new IllegalArgumentException("hide " + key + " must be a string list");
        }
        return section.getStringList(key);
    }

    private static Set<String> normalized(NativeYaml.Section section, String key) {
        Set<String> out = new LinkedHashSet<String>();
        for (String value : strings(section, key)) {
            String n = HidePolicyEngine.normalize(value);
            if (n.length() > 512) throw new IllegalArgumentException("hide rule too long");
            if (!n.isEmpty()) out.add(n);
        }
        if (out.size() > 4096) throw new IllegalArgumentException("too many hide filters");
        return Collections.unmodifiableSet(out);
    }
}
