package codes.castled.allium.pack;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Generates the core resource pack from an {@link AssetManifest}. The same manifest and textures
 * always produce a byte-identical zip: files are sorted, stored uncompressed (no zlib
 * dependence), and carry one fixed timestamp and no extra fields.
 *
 * <p>Layout, for each ready tool on carrier {@code C} with states {@code S}:
 * <ul>
 *   <li>Tools use their legacy item model keys and model data. Clients through 1.21.3 also have
 *       numeric carrier overrides, with one closing override after each range.</li>
 *   <li>From 1.21.4 the tool item definitions resolve directly. Only the Invsee pane still needs a
 *       modern carrier dispatch.</li>
 * </ul>
 * Charge states are model selections on one stack, never item swaps.
 */
public final class CorePackBuilder {

    /** Fixed entry time; DOS time has no zone, so this is the same everywhere. */
    private static final LocalDateTime ENTRY_TIME = LocalDateTime.of(2000, 1, 1, 0, 0, 0);

    @FunctionalInterface
    public interface TextureSource {
        byte[] read(AssetManifest.Texture texture) throws IOException;
    }

    private CorePackBuilder() {
    }

    /**
     * @param verifyProvenance require each texture's bytes to match the manifest's sha256; off only
     *                         for local exports that substitute server-only art
     */
    public static SortedMap<String, byte[]> files(AssetManifest manifest, TextureSource textures, boolean verifyProvenance) throws IOException {
        return files(manifest, textures, verifyProvenance, null);
    }

    static SortedMap<String, byte[]> files(AssetManifest manifest, TextureSource textures, boolean verifyProvenance,
                                           Path sfAssets) throws IOException {
        SortedMap<String, byte[]> files = new TreeMap<>();
        String ns = manifest.namespace();
        AssetManifest.PackSpec spec = manifest.pack();
        String overlay = spec.overlayDirectory() + "/";
        boolean spawnerGeometry = sfAssets != null && manifest.tool("spawner_changer").filter(AssetManifest.Tool::ready).isPresent();
        files.put("pack.mcmeta", json(packMcmeta(manifest, spawnerGeometry)));
        byte[] hint = json(Map.of(CommandHintAssets.KEY, CommandHintAssets.DEFAULT_TEXT));
        CommandHintAssets.PATHS.forEach(path -> files.put(path, hint));

        Map<String, List<Dispatch>> byCarrier = new TreeMap<>();
        Map<String, List<Dispatch>> modernDispatches = new TreeMap<>();
        for (AssetManifest.Tool tool : manifest.readyTools()) {
            for (AssetManifest.State state : tool.states()) {
                String model = stateModel(ns, tool, state);
                String texture = texture(files, ns, manifest, tool, state, textures, verifyProvenance, sfAssets);
                if (spawnerGeometry && tool.id().equals("spawner_changer")) {
                    var modern = LegacySpawnerModel.modern(Files.readString(sfAssets.resolve("models/items/spawner_changer.json")), texture);
                    files.put(LegacySpawnerModel.MODERN_OVERLAY + "/" + modelPath(model), json(modern));
                    files.put(modelPath(model), json(LegacySpawnerModel.legacy(modern)));
                } else {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("parent", tool.modelParent());
                    body.put("textures", Map.of("layer0", texture));
                    files.put(modelPath(model), json(body));
                }
                Dispatch dispatch = new Dispatch(state.customModelData(), model);
                byCarrier.computeIfAbsent(tool.carrier(), carrier -> new ArrayList<>()).add(dispatch);
                if (state.itemModel() == null) {
                    modernDispatches.computeIfAbsent(tool.carrier(), carrier -> new ArrayList<>()).add(dispatch);
                } else {
                    byte[] definition = json(Map.of("model", modelRef(model)));
                    files.put(itemDefinitionPath(state.itemModel()), definition);
                    for (String alias : state.modelAliases()) {
                        files.put(modelPath(itemModelTarget(alias)), json(Map.of("parent", model)));
                        files.put(itemDefinitionPath(alias), definition);
                    }
                }
            }
        }

        for (Map.Entry<String, List<Dispatch>> e : byCarrier.entrySet()) {
            String carrier = e.getKey();
            AssetManifest.Carrier vanilla = manifest.carriers().get(carrier);
            if (vanilla == null) {
                throw new IOException("carrier " + carrier + " has no vanilla model in the manifest");
            }
            String vanillaCopy = ns + ":item/vanilla/" + carrier;
            files.put(modelPath(vanillaCopy), json(vanilla.vanillaModel()));

            List<Map<String, Object>> overrides = new ArrayList<>();
            for (Dispatch d : withClosers(e.getValue())) {
                overrides.add(override(d.value(), d.model() == null ? vanillaCopy : d.model()));
            }
            Map<String, Object> carrierModel = new LinkedHashMap<>(vanilla.vanillaModel());
            // The carrier's own vanilla overrides (a fishing rod's cast look) stay, first: the last
            // matching override wins, so Allium's values still pick their models.
            List<Object> combined = new ArrayList<>();
            if (vanilla.vanillaModel().get("overrides") instanceof List<?> own) {
                combined.addAll(own);
            }
            combined.addAll(overrides);
            carrierModel.put("overrides", combined);
            files.put("assets/minecraft/models/item/" + carrier + ".json", json(carrierModel));

        }
        for (var e : modernDispatches.entrySet()) {
            AssetManifest.Carrier vanilla = manifest.carriers().get(e.getKey());
            Object vanillaModel = vanilla.vanillaItem().get("model");
            List<Object> entries = new ArrayList<>();
            for (Dispatch d : withClosers(e.getValue())) {
                entries.add(d.model() == null ? entry(d.value(), vanillaModel) : entry(d.value(), d.model()));
            }
            Map<String, Object> carrierItem = new LinkedHashMap<>(vanilla.vanillaItem());
            carrierItem.put("model", rangeDispatch(entries, vanillaModel));
            files.put(overlay + "assets/minecraft/items/" + e.getKey() + ".json", json(carrierItem));
        }
        return files;
    }

    private static String texture(Map<String, byte[]> files, String namespace, AssetManifest manifest,
                                  AssetManifest.Tool tool, AssetManifest.State state, TextureSource textures,
                                  boolean verifyProvenance, Path sfAssets) throws IOException {
        String legacyPath = sfAssets == null ? null : switch (tool.id()) {
            case "lazy_axe" -> "tree_axe.png";
            case "spawner_changer" -> "spawner_changer.png";
            case "handcuffs", "claim_handcuffs" -> "handcuffs/" + state.itemModel().substring("nexo:".length()) + ".png";
            case "mob_disarmer", "phantom_obliterator" -> "specials/" + state.itemModel().substring("nexo:".length()) + ".png";
            default -> null;
        };
        if (legacyPath != null) {
            String id = namespace + ":item/" + tool.id() + "/" + state.key();
            files.put(texturePath(id), Files.readAllBytes(sfAssets.resolve("textures/items").resolve(legacyPath)));
            return id;
        }
        if (state.texture().startsWith("minecraft:")) return state.texture();
        AssetManifest.Texture texture = manifest.texture(state.texture())
                .orElseThrow(() -> new IOException("no manifest texture " + state.texture()));
        byte[] png = textures.read(texture);
        if (verifyProvenance && !texture.sha256().equals(sha256(png))) {
            throw new IOException(texture.file() + " does not match its recorded sha256; update the manifest's provenance");
        }
        files.put(texturePath(state.texture()), png);
        return state.texture();
    }

    /** A value and the model it selects; {@code model == null} closes back to vanilla. */
    record Dispatch(int value, String model) {
    }

    static List<Dispatch> withClosers(List<Dispatch> used) {
        List<Dispatch> sorted = new ArrayList<>(used);
        sorted.sort(Comparator.comparingInt(Dispatch::value));
        TreeSet<Integer> values = new TreeSet<>();
        sorted.forEach(d -> values.add(d.value()));
        List<Dispatch> out = new ArrayList<>();
        for (Dispatch d : sorted) {
            out.add(d);
            if (!values.contains(d.value() + 1)) {
                out.add(new Dispatch(d.value() + 1, null));
            }
        }
        return out;
    }

    static Map<String, Object> packMcmeta(AssetManifest manifest, boolean spawnerGeometry) {
        AssetManifest.PackSpec spec = manifest.pack();
        Map<String, Object> pack = new LinkedHashMap<>();
        pack.put("description", spec.description());
        pack.put("pack_format", spec.baseFormat());
        // Formats up to 64 still read supported_formats; 26.3 requires it to match min/max (or end at 64).
        pack.put("supported_formats", List.of(spec.baseFormat(), spec.maxFormat()));
        pack.put("min_format", spec.baseFormat());
        pack.put("max_format", spec.maxFormat());
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("directory", spec.overlayDirectory());
        entry.put("formats", List.of(spec.overlayMinFormat(), spec.maxFormat()));
        entry.put("min_format", spec.overlayMinFormat());
        entry.put("max_format", spec.maxFormat());
        List<Map<String, Object>> overlayEntries = new ArrayList<>();
        overlayEntries.add(entry);
        if (spawnerGeometry) {
            Map<String, Object> geometry = new LinkedHashMap<>();
            geometry.put("directory", LegacySpawnerModel.MODERN_OVERLAY);
            geometry.put("formats", List.of(LegacySpawnerModel.MODERN_FORMAT, spec.maxFormat()));
            geometry.put("min_format", LegacySpawnerModel.MODERN_FORMAT);
            geometry.put("max_format", spec.maxFormat());
            overlayEntries.add(geometry);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("pack", pack);
        root.put("overlays", Map.of("entries", overlayEntries));
        return root;
    }

    public static byte[] zip(SortedMap<String, byte[]> files) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            out.setMethod(ZipOutputStream.STORED);
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                byte[] data = file.getValue();
                CRC32 crc = new CRC32();
                crc.update(data);
                ZipEntry entry = new ZipEntry(file.getKey());
                entry.setMethod(ZipEntry.STORED);
                entry.setSize(data.length);
                entry.setCompressedSize(data.length);
                entry.setCrc(crc.getValue());
                entry.setTimeLocal(ENTRY_TIME);
                out.putNextEntry(entry);
                out.write(data);
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    public static String stateModel(String ns, AssetManifest.Tool tool, AssetManifest.State state) {
        return state.itemModel() == null ? ns + ":item/" + tool.id() + "/" + state.key() : itemModelTarget(state.itemModel());
    }

    /** The model file addressed by an item_model component before the 1.21.4 format change. */
    static String itemModelTarget(String id) {
        return id.replaceFirst(":", ":item/");
    }

    public static String modelPath(String id) {
        int colon = id.indexOf(':');
        return "assets/" + id.substring(0, colon) + "/models/" + id.substring(colon + 1) + ".json";
    }

    public static String texturePath(String id) {
        int colon = id.indexOf(':');
        return "assets/" + id.substring(0, colon) + "/textures/" + id.substring(colon + 1) + ".png";
    }

    public static String itemDefinitionPath(String id) {
        int colon = id.indexOf(':');
        return "assets/" + id.substring(0, colon) + "/items/" + id.substring(colon + 1) + ".json";
    }

    public static String sha1(byte[] data) {
        return digest("SHA-1", data);
    }

    public static String sha256(byte[] data) {
        return digest("SHA-256", data);
    }

    private static String digest(String algorithm, byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, Object> override(int value, String model) {
        Map<String, Object> predicate = new LinkedHashMap<>();
        predicate.put("custom_model_data", value);
        Map<String, Object> override = new LinkedHashMap<>();
        override.put("predicate", predicate);
        override.put("model", model);
        return override;
    }

    private static Map<String, Object> entry(int threshold, Object model) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("threshold", threshold);
        entry.put("model", model instanceof String id ? modelRef(id) : model);
        return entry;
    }

    private static Map<String, Object> modelRef(String id) {
        Map<String, Object> ref = new LinkedHashMap<>();
        ref.put("type", "minecraft:model");
        ref.put("model", id);
        return ref;
    }

    private static Map<String, Object> rangeDispatch(List<Object> entries, Object fallback) {
        Map<String, Object> dispatch = new LinkedHashMap<>();
        dispatch.put("type", "minecraft:range_dispatch");
        // Unqualified "custom_model_data" resolves identically to "minecraft:custom_model_data" in
        // Minecraft 1.21.4+ and matches Nexo's property string so ResourcePackManager merges entries.
        dispatch.put("property", "custom_model_data");
        dispatch.put("entries", entries);
        dispatch.put("fallback", fallback);
        return dispatch;
    }

    private static byte[] json(Object value) {
        return (Json.write(value) + "\n").getBytes(StandardCharsets.UTF_8);
    }
}
