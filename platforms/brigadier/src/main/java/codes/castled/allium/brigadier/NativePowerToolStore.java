package codes.castled.allium.brigadier;

import codes.castled.allium.item.ItemHmacSigner;
import codes.castled.allium.pack.Json;
import codes.castled.allium.tool.powertool.PowerToolCodec;
import codes.castled.allium.tool.powertool.PowerToolCodec.DecodedInline;
import codes.castled.allium.tool.powertool.PowerToolSecurity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** Signed item state and reusable native definitions. No file reads on the interaction path. */
final class NativePowerToolStore {
    private static final int MAX_LENGTH = 12_000;
    private final ItemHmacSigner signer;
    private final Path folder;
    private final Map<String, Definition> library = new TreeMap<>();

    record Definition(String item, DecodedInline actions, boolean enabled) {}
    record Tool(String instance, String name, DecodedInline actions, int remaining, long rechargeAt) {
        Tool charges(int count, long next) {
            return new Tool(instance, name, actions, count, next);
        }

        String id() {
            return name == null ? instance : name;
        }
    }

    NativePowerToolStore(Path root) throws IOException {
        folder = root.resolve("tools/powertools");
        Files.createDirectories(folder);
        signer = ItemHmacSigner.loadOrGenerate(root.resolve(".powertool-key"));
        reload();
    }

    static String name(String input) {
        String key = PowerToolSecurity.normalizeToolName(input);
        if (!PowerToolSecurity.isValidToolName(key)) throw new IllegalArgumentException("use 2–48 letters, digits or underscores");
        return key;
    }

    Set<String> names() { return library.keySet(); }
    Definition get(String name) { return library.get(name); }

    void reload() throws IOException {
        Map<String, Definition> loaded = new TreeMap<>();
        try (var files = Files.newDirectoryStream(folder, "*.json")) {
            for (Path file : files) {
                String filename = file.getFileName().toString();
                String name = filename.substring(0, filename.length() - 5);
                if (!PowerToolSecurity.isValidToolName(name)) continue;
                try {
                    if (Files.size(file) > MAX_LENGTH * 4L) throw new IllegalArgumentException("definition too large");
                    var doc = Json.parseObject(Files.readString(file));
                    if (!(doc.get("item") instanceof String item) || !(doc.get("enabled") instanceof Boolean enabled))
                        throw new IllegalArgumentException("expected item and enabled");
                    var actions = PowerToolCodec.decodeInlineJson(Json.write(doc.get("actions")));
                    validate(actions);
                    loaded.put(name, new Definition(item, actions, enabled));
                } catch (IllegalArgumentException | IOException invalid) {
                    System.err.println("[Allium] Skipped powertool " + filename + ": " + invalid.getMessage());
                }
            }
        }
        library.clear();
        library.putAll(loaded);
    }

    void save(String name, Definition definition, boolean overwrite) throws IOException {
        Path file = folder.resolve(name(name) + ".json");
        if (!overwrite && Files.exists(file)) throw new IllegalArgumentException("tool already exists, use --overwrite");
        validate(definition.actions());
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("item", definition.item());
        doc.put("enabled", definition.enabled());
        doc.put("actions", Json.parseObject(json(definition.actions())));
        Path tmp = Files.createTempFile(folder, "pt-", ".tmp");
        try {
            Files.writeString(tmp, Json.write(doc) + "\n");
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            library.put(name, definition);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    void delete(String name) throws IOException {
        Files.delete(folder.resolve(name(name) + ".json"));
        library.remove(name);
    }

    private static String json(DecodedInline actions) {
        return PowerToolCodec.encodeInlineJson(actions.parameters(), actions.usePermission());
    }

    private static void validate(DecodedInline actions) {
        if (!actions.parameters().hasBindings()) throw new IllegalArgumentException("no actions");
        for (var binding : actions.parameters().bindings().values()) {
            if (!NativePowerToolEditor.TRIGGERS.contains(binding.trigger().id()))
                throw new IllegalArgumentException("unsupported trigger " + binding.trigger().id());
            for (var action : binding.actions()) {
                if (!NativePowerToolEditor.ACTIONS.contains(action.type()))
                    throw new IllegalArgumentException("unsupported action " + action.type());
            }
        }
    }

    static Tool fresh(String name, DecodedInline actions) {
        return new Tool(UUID.randomUUID().toString(), name, actions, actions.parameters().uses().max(), 0);
    }

    String encode(String item, Tool tool) {
        String payload = tool.name() == null ? json(tool.actions()) : "@" + tool.name();
        String state = tool.remaining() + "|" + tool.rechargeAt() + "|" + payload;
        String signed = signer.sign("native", item, "powertool", tool.instance(), Map.of("state", state));
        String value = tool.instance() + "|" + signed + "|" + state;
        if (value.length() > MAX_LENGTH) throw new IllegalArgumentException("too many actions on this item");
        return value;
    }

    /** Verify the exact bytes and material before parsing any client-supplied action data. */
    Tool read(NativePlatform.ToolStack stack) {
        String raw = stack.binding();
        if (raw == null || raw.length() > MAX_LENGTH) return null;
        String[] fields = raw.split("[|]", 3);
        if (fields.length != 3 || !signer.verify("native", stack.itemId(), "powertool", fields[0],
                Map.of("state", fields[2]), fields[1])) return null;
        String[] state = fields[2].split("[|]", 3);
        if (state.length != 3) return null;
        try {
            String name = state[2].startsWith("@") ? state[2].substring(1) : null;
            Definition saved = name == null ? null : library.get(name);
            if (name != null && (saved == null || !saved.enabled())) return null;
            DecodedInline actions = saved == null ? PowerToolCodec.decodeInlineJson(state[2]) : saved.actions();
            return new Tool(fields[0], name, actions, Integer.parseInt(state[0]), Long.parseLong(state[1]));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
