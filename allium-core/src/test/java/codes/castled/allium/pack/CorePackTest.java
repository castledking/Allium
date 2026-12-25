package codes.castled.allium.pack;

import codes.castled.allium.tool.disarmer.DisarmerCharges;
import codes.castled.allium.tool.disarmer.DisarmerVisualState;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

class CorePackTest {

    private static final Path ROOT = Path.of("..", "pack").toAbsolutePath().normalize();
    private static final String DIAMOND_SWORD_MODEL = "{\"parent\":\"minecraft:item/handheld\",\"textures\":{\"layer0\":\"minecraft:item/diamond_sword\"}}";
    private static final String DIAMOND_SWORD_ITEM = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"minecraft:item/diamond_sword\"}}";
    private static final String NETHERITE_SWORD_MODEL = "{\"parent\":\"minecraft:item/handheld\",\"textures\":{\"layer0\":\"minecraft:item/netherite_sword\"}}";
    private static final String NETHERITE_SWORD_ITEM = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"minecraft:item/netherite_sword\"}}";
    private static final String NETHERITE_AXE_MODEL = "{\"parent\":\"minecraft:item/handheld\",\"textures\":{\"layer0\":\"minecraft:item/netherite_axe\"}}";
    private static final String BLAZE_ROD_MODEL = "{\"parent\":\"minecraft:item/handheld\",\"textures\":{\"layer0\":\"minecraft:item/blaze_rod\"}}";
    private static final String PANE_MODEL = "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"minecraft:block/light_gray_stained_glass\"}}";
    private static final String PANE_ITEM = "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"minecraft:item/light_gray_stained_glass_pane\"}}";

    private static AssetManifest manifest() throws IOException {
        return AssetManifest.parse(Files.readString(ROOT.resolve("manifest.json")));
    }

    private static SortedMap<String, byte[]> build(AssetManifest manifest) throws IOException {
        return CorePackBuilder.files(manifest, t -> Files.readAllBytes(ROOT.resolve(t.file())), true);
    }

    /** The vanilla files the pack touches, identical on every validated lane (checked live against client jars). */
    private static VanillaAssets vanilla(boolean itemDefinitions) {
        Map<String, String> files = new HashMap<>();
        files.put("assets/minecraft/models/item/diamond_sword.json", DIAMOND_SWORD_MODEL);
        files.put("assets/minecraft/models/item/netherite_sword.json", NETHERITE_SWORD_MODEL);
        files.put("assets/minecraft/models/item/netherite_axe.json", NETHERITE_AXE_MODEL);
        files.put("assets/minecraft/models/item/blaze_rod.json", BLAZE_ROD_MODEL);
        files.put("assets/minecraft/models/item/light_gray_stained_glass_pane.json", PANE_MODEL);
        if (itemDefinitions) {
            files.put("assets/minecraft/models/item/fishing_rod.json",
                    "{\"parent\":\"minecraft:item/handheld_rod\",\"textures\":{\"layer0\":\"minecraft:item/fishing_rod\"}}");
            files.put("assets/minecraft/items/fishing_rod.json", "{\"model\":{\"type\":\"minecraft:condition\",\"on_false\":{\"type\":"
                    + "\"minecraft:model\",\"model\":\"minecraft:item/fishing_rod\"},\"on_true\":{\"type\":\"minecraft:model\",\"model\":"
                    + "\"minecraft:item/fishing_rod_cast\"},\"property\":\"minecraft:fishing_rod/cast\"}}");
            files.put("assets/minecraft/items/diamond_sword.json", DIAMOND_SWORD_ITEM);
            files.put("assets/minecraft/items/netherite_sword.json", NETHERITE_SWORD_ITEM);
            files.put("assets/minecraft/items/light_gray_stained_glass_pane.json", PANE_ITEM);
        } else {
            files.put("assets/minecraft/models/item/fishing_rod.json", "{\"parent\":\"item/handheld_rod\",\"textures\":{\"layer0\":"
                    + "\"item/fishing_rod\"},\"overrides\":[{\"predicate\":{\"cast\":1},\"model\":\"item/fishing_rod_cast\"}]}");
        }
        return new VanillaAssets("test-vanilla",
                Set.of("minecraft:item/handheld", "minecraft:item/generated", "minecraft:item/diamond_sword",
                        "minecraft:item/netherite_sword", "minecraft:item/light_gray_stained_glass_pane",
                        "minecraft:item/handheld_rod", "minecraft:item/fishing_rod", "minecraft:item/fishing_rod_cast"),
                Set.of("minecraft:item/diamond_sword", "minecraft:item/netherite_sword",
                        "minecraft:block/light_gray_stained_glass", "minecraft:item/fishing_rod",
                        "minecraft:item/netherite_axe", "minecraft:item/blaze_rod"),
                itemDefinitions ? Set.of("minecraft:diamond_sword", "minecraft:netherite_sword",
                        "minecraft:light_gray_stained_glass_pane", "minecraft:fishing_rod") : Set.of(),
                files);
    }

    @Test
    void manifestAllocatesEveryCoreToolWithoutCollisions() throws IOException {
        AssetManifest manifest = manifest();
        assertEquals(List.of(), PackValidator.manifest(manifest));
        assertEquals(List.of("handcuffs", "mob_disarmer", "phantom_obliterator", "item_renamer", "lazy_axe", "claim_handcuffs", "spawner_changer", "gui_slot"),
                manifest.tools().stream().map(AssetManifest.Tool::id).toList());
        AssetManifest.Tool disarmer = manifest.tool("mob_disarmer").orElseThrow();
        assertTrue(disarmer.ready());
        assertEquals("diamond_sword", disarmer.carrier());
        assertEquals(List.of("full", "two_thirds", "one_third", "empty"), disarmer.states().stream().map(AssetManifest.State::key).toList());
        for (AssetManifest.Texture texture : manifest.textures()) {
            assertTrue(texture.distributable());
            assertFalse(texture.author().isBlank() || texture.origin().isBlank() || texture.license().isBlank());
        }
    }

    @Test
    void generationIsDeterministicAndStructurallyValid() throws IOException {
        AssetManifest manifest = manifest();
        SortedMap<String, byte[]> first = build(manifest);
        byte[] zip = CorePackBuilder.zip(first);
        byte[] again = CorePackBuilder.zip(build(manifest));
        assertArrayEquals(zip, again, "same manifest must give a byte-identical zip");
        assertEquals(CorePackBuilder.sha1(zip), CorePackBuilder.sha1(again));
        assertEquals(List.of(), PackValidator.structure(first, manifest));
        SortedMap<String, byte[]> unzipped = PackValidator.unzip(zip);
        assertEquals(first.keySet(), unzipped.keySet());
        assertEquals(List.of(), PackValidator.structure(unzipped, manifest));
        assertTrue(first.containsKey("assets/nexo/models/item/mob_disarmer.json"));
        assertTrue(first.containsKey("assets/nexo/items/mob_disarmer.json"));
        assertTrue(first.containsKey("assets/nexo/items/phantom_obliterator.json"));
        assertTrue(first.containsKey("assets/nexo/items/handcuffs.json"));
        assertTrue(first.containsKey("assets/nexo/items/claim_handcuffs.json"));
        assertTrue(first.containsKey("assets/nexo/items/tree_axe.json"));
        assertTrue(first.containsKey("assets/nexo/items/spawner_changer.json"));
        assertTrue(first.containsKey("allium_item_definitions/assets/minecraft/items/light_gray_stained_glass_pane.json"));
        assertEquals(Map.of(CommandHintAssets.KEY, CommandHintAssets.DEFAULT_TEXT),
                Json.parseObject(new String(first.get("assets/minecraft/lang/en_us.json"), StandardCharsets.UTF_8)));
        assertFalse(first.keySet().stream().anyMatch(path -> path.contains("/assets/minecraft/items/")
                && !path.endsWith("light_gray_stained_glass_pane.json")));
        assertFalse(first.containsKey("assets/allium/models/item/mob_disarmer.json"));
        assertFalse(first.keySet().stream().anyMatch(path -> path.contains("/broken.") || path.contains("name_tag")));
    }

    @Test
    void everyLaneFormatReadsThePackAndOverlaysApplyFromFormat46() throws IOException {
        Map<String, Object> mcmeta = Json.parseObject(new String(build(manifest()).get("pack.mcmeta"), StandardCharsets.UTF_8));
        Map<String, List<String>> expected = new TreeMap<>(Map.of(
                "15", List.of(), "18", List.of(), "42", List.of(), "46", List.of("allium_item_definitions"),
                "64", List.of("allium_item_definitions"), "69.0", List.of("allium_item_definitions"),
                "97.1", List.of("allium_item_definitions"), "104.0", List.of("allium_item_definitions")));
        expected.forEach((format, overlays) -> {
            PackFormatRules.Result result = PackFormatRules.evaluate(mcmeta, PackFormatRules.Format.parse(format));
            assertTrue(result.compatible(), format + " " + result.errors());
            assertEquals(overlays, result.overlays(), format);
        });
        assertFalse(PackFormatRules.evaluate(mcmeta, PackFormatRules.Format.parse("105.0")).compatible());
        assertFalse(PackFormatRules.evaluate(mcmeta, PackFormatRules.Format.parse("14")).compatible());
    }

    @Test
    void format65AndUpRulesMatchTheDecompiledValidator() {
        // A pack reaching format 64 or lower needs supported_formats that starts at min_format.
        assertError(Map.of("description", "x", "pack_format", 15L, "min_format", 15L, "max_format", 97L), "needs supported_formats");
        assertError(Map.of("description", "x", "pack_format", 15L, "min_format", 15L, "max_format", 97L,
                "supported_formats", List.of(16L, 97L)), "starts at 16");
        assertError(Map.of("description", "x", "pack_format", 15L, "min_format", 15L, "max_format", 97L,
                "supported_formats", List.of(15L, 90L)), "ends at 90");
        assertError(Map.of("description", "x", "min_format", 15L, "max_format", 97L,
                "supported_formats", List.of(15L, 64L)), "needs pack_format");
        // Above 64 only, supported_formats is not allowed and pack_format is optional.
        assertError(Map.of("description", "x", "min_format", 65L, "max_format", 97L, "supported_formats", List.of(65L, 97L)),
                "must not declare supported_formats");
        assertTrue(PackFormatRules.evaluate(Map.of("pack", Map.of("description", "x", "min_format", 65L, "max_format", List.of(97L, 1L))),
                PackFormatRules.Format.parse("97.1")).compatible());
        assertFalse(PackFormatRules.evaluate(Map.of("pack", Map.of("description", "x", "min_format", 65L, "max_format", List.of(97L, 0L))),
                PackFormatRules.Format.parse("97.1")).compatible(), "[97, 0] stops before 97.1");
        // Overlays: once any overlay reaches 64 or lower, every overlay needs formats.
        Map<String, Object> pack = Map.of("description", "x", "pack_format", 15L, "min_format", 15L, "max_format", 97L,
                "supported_formats", List.of(15L, 97L));
        Map<String, Object> overlays = Map.of("entries", List.of(
                Map.of("directory", "a", "formats", List.of(46L, 97L), "min_format", 46L, "max_format", 97L),
                Map.of("directory", "b", "min_format", 70L, "max_format", 97L)));
        PackFormatRules.Result result = PackFormatRules.evaluate(Map.of("pack", pack, "overlays", overlays), PackFormatRules.Format.parse("97.1"));
        assertTrue(result.errors().stream().anyMatch(e -> e.contains("Overlay \"b\" is missing formats")), result.errors().toString());
    }

    @Test
    void olderClientsFollowTheirOwnRules() {
        Map<String, Object> pack = Map.of("pack", Map.of("description", "x", "pack_format", 15L, "supported_formats", List.of(18L, 64L)));
        assertTrue(PackFormatRules.evaluate(pack, PackFormatRules.Format.parse("15")).compatible(), "1.20.1 reads only pack_format");
        PackFormatRules.Result ranged = PackFormatRules.evaluate(pack, PackFormatRules.Format.parse("64"));
        assertFalse(ranged.compatible(), "supported_formats without pack_format falls back to pack_format");
        assertFalse(PackFormatRules.evaluate(Map.of("pack", Map.of("description", "x", "pack_format", 18L)),
                PackFormatRules.Format.parse("15")).compatible());
    }

    @Test
    void laneValidationRendersEveryStateThroughCarrierAndItemModelAndKeepsVanillaElsewhere() throws IOException {
        AssetManifest manifest = manifest();
        SortedMap<String, byte[]> files = build(manifest);
        for (String format : List.of("15", "42", "46", "64", "97.1", "104.0")) {
            PackFormatRules.Format client = PackFormatRules.Format.parse(format);
            PackValidator.Report report = PackValidator.lane(format, client, files, manifest, vanilla(client.major() >= 46));
            assertEquals(List.of(), report.errors(), format);
            assertTrue(report.clean(), format);
            if (client.major() < 46) {
                assertEquals("nexo:item/mob_disarmer_2-3", report.renders().get("diamond_sword cmd=1005"), format);
                assertEquals("nexo:item/mob_disarmer_0-3", report.renders().get("diamond_sword cmd=1007"), format);
                assertTrue(report.renders().get("diamond_sword cmd=1008").endsWith("diamond_sword"), format + " closer");
                assertTrue(report.renders().get("diamond_sword cmd=none").endsWith("diamond_sword"), format);
                assertEquals("nexo:item/tree_axe", report.renders().get("netherite_axe cmd=1001"), format);
            }
            if (client.major() >= 42) {
                assertEquals("nexo:item/mob_disarmer_1-3", report.renders().get("item_model nexo:mob_disarmer_1-3"), format);
                assertEquals("nexo:item/tree_axe", report.renders().get("item_model nexo:tree_axe"), format);
                assertEquals("nexo:item/spawner_changer", report.renders().get("item_model nexo:spawner_changer"), format);
            }
        }
    }

    @Test
    void handcuffStatesShareTheFishingRodAndPlainRodsKeepTheirCastLook() throws IOException {
        AssetManifest manifest = manifest();
        assertEquals(List.of(), PackValidator.manifest(manifest));
        SortedMap<String, byte[]> files = build(manifest);
        Map<String, Object> rod = Json.parseObject(new String(files.get("assets/minecraft/models/item/fishing_rod.json"), StandardCharsets.UTF_8));
        List<?> overrides = (List<?>) rod.get("overrides");
        assertEquals(Map.of("predicate", Map.of("cast", 1L), "model", "item/fishing_rod_cast"), overrides.get(0),
                "vanilla's cast override comes first, so Allium's values still win");
        assertEquals("item/handheld_rod", rod.get("parent"));
        assertFalse(files.containsKey("allium_item_definitions/assets/minecraft/items/fishing_rod.json"));
        var older = PackValidator.lane("1.20", PackFormatRules.Format.parse("15"), files, manifest, vanilla(false));
        assertTrue(older.clean(), older.errors().toString());
        assertEquals("nexo:item/handcuffs", older.renders().get("fishing_rod cmd=1012"));
        assertEquals("nexo:item/handcuffs_restrained", older.renders().get("fishing_rod cmd=1013"));
        assertEquals("nexo:item/claim_handcuffs", older.renders().get("fishing_rod cmd=1014"));
        assertEquals("nexo:item/claim_handcuffs_restrained", older.renders().get("fishing_rod cmd=1015"));
        assertTrue(older.renders().get("fishing_rod cmd=1016").endsWith("fishing_rod"));
        var modern = PackValidator.lane("26.3", PackFormatRules.Format.parse("97.1"), files, manifest, vanilla(true));
        assertTrue(modern.clean(), modern.errors().toString());
        assertEquals("nexo:item/handcuffs_restrained", modern.renders().get("item_model template:fishing_rod_locked"));
        assertEquals("nexo:item/phantom_obliterator", modern.renders().get("item_model nexo:phantom_obliterator"));
    }

    @Test
    void validatorCatchesCollisionsUnusedFilesBrokenReferencesAndBadTextures() throws IOException {
        AssetManifest manifest = manifest();
        AssetManifest.Tool cuffs = manifest.tools().get(0);
        AssetManifest colliding = new AssetManifest(manifest.schema(), manifest.namespace(), manifest.pack(),
                manifest.carriers(), List.of(cuffs, new AssetManifest.Tool("extra", "allium:extra", "stick", "x", "planned",
                new AssetManifest.Range(1012, 1014), null, List.of(new AssetManifest.State("default", 1012, null, null)))),
                manifest.textures());
        assertTrue(PackValidator.manifest(colliding).stream().anyMatch(e -> e.contains("collides with")), "reserved slots collide too");

        SortedMap<String, byte[]> files = build(manifest);
        files.put("assets/allium/textures/item/stray.png", files.get("assets/allium/textures/item/mob_disarmer/full.png"));
        assertTrue(PackValidator.structure(files, manifest).stream().anyMatch(e -> e.contains("stray.png is not referenced")));

        files = build(manifest);
        files.remove("assets/allium/textures/item/mob_disarmer/empty.png");
        PackValidator.Report report = PackValidator.lane("15", PackFormatRules.Format.parse("15"), files, manifest, vanilla(false));
        assertTrue(report.errors().stream().anyMatch(e -> e.contains("texture allium:item/mob_disarmer/empty does not resolve")), report.errors().toString());

        assertTrue(PackValidator.png(new byte[40]).isPresent());
        byte[] wide = files.get("assets/allium/textures/item/mob_disarmer/full.png").clone();
        wide[19] = 32; // width 32, height 16
        assertTrue(PackValidator.png(wide).orElseThrow().contains("32x16"));

        assertThrows(IOException.class, () -> CorePackBuilder.files(manifest, t -> new byte[]{1, 2, 3}, true),
                "textures must match their recorded provenance hash");
    }

    @Test
    void serverOnlyArtIsRefusedInTheCommittedManifestButAllowedInALocalExport() throws IOException {
        AssetManifest manifest = manifest();
        List<AssetManifest.Texture> textures = new java.util.ArrayList<>(manifest.textures());
        AssetManifest.Texture first = textures.get(0);
        textures.set(0, new AssetManifest.Texture(first.id(), first.file(), first.sha256(), "SF", "$SF/...", "server-only", false));
        AssetManifest serverOnly = new AssetManifest(manifest.schema(), manifest.namespace(), manifest.pack(),
                manifest.carriers(), manifest.tools(), textures);
        assertTrue(PackValidator.manifest(serverOnly).stream().anyMatch(e -> e.contains("is not distributable")));
        assertEquals(List.of(), PackValidator.manifest(serverOnly, true), "sf_export.py's derived manifest is never committed");
    }

    @Test
    void validatorRejectsAShadowedCarrierThatDriftsFromVanilla() throws IOException {
        AssetManifest manifest = manifest();
        SortedMap<String, byte[]> files = build(manifest);
        Map<String, String> drifted = new HashMap<>();
        drifted.put("assets/minecraft/models/item/diamond_sword.json", "{\"parent\":\"minecraft:item/handheld\",\"textures\":{\"layer0\":\"minecraft:item/diamond_sword_v2\"}}");
        VanillaAssets future = new VanillaAssets("future", Set.of("minecraft:item/handheld"), Set.of("minecraft:item/diamond_sword_v2"), Set.of(), drifted);
        PackValidator.Report report = PackValidator.lane("15", PackFormatRules.Format.parse("15"), files, manifest, future);
        assertTrue(report.errors().stream().anyMatch(e -> e.contains("differs from vanilla")), report.errors().toString());
    }

    @Test
    void visualStateFollowsChargesAndBreakage() {
        assertEquals(DisarmerVisualState.FULL, DisarmerVisualState.of(DisarmerCharges.full(3), 3));
        assertEquals(DisarmerVisualState.TWO_THIRDS, DisarmerVisualState.of(new DisarmerCharges(2, 0L, false, 1L), 3));
        assertEquals(DisarmerVisualState.ONE_THIRD, DisarmerVisualState.of(new DisarmerCharges(1, 0L, false, 2L), 3));
        assertEquals(DisarmerVisualState.EMPTY, DisarmerVisualState.of(new DisarmerCharges(0, 99L, false, 3L), 3));
        assertEquals(DisarmerVisualState.BROKEN, DisarmerVisualState.of(new DisarmerCharges(2, 0L, true, 3L), 3));
        assertEquals(DisarmerVisualState.TWO_THIRDS, DisarmerVisualState.of(new DisarmerCharges(4, 0L, false, 1L), 5));
        assertEquals(DisarmerVisualState.ONE_THIRD, DisarmerVisualState.of(new DisarmerCharges(2, 0L, false, 1L), 5));
        assertEquals(DisarmerVisualState.ONE_THIRD, DisarmerVisualState.of(new DisarmerCharges(1, 0L, false, 1L), 5));
    }

    @Test
    void jsonRoundTripsAndRejectsDuplicateKeys() {
        Object value = Json.parse("{\"a\":[1,2.5,\"\\u00a76x\",true,null],\"b\":{}}");
        assertEquals("{\"a\":[1,2.5,\"\\u00a76x\",true,null],\"b\":{}}", Json.write(value));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\":1,\"a\":2}"));
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{\"a\":1} x"));
    }

    @Test
    void packIconAndDescriptionValidateCleanly() throws IOException {
        AssetManifest manifest = manifest();
        assertEquals("§dAllium Resources §7v1.0", manifest.pack().description());
        SortedMap<String, byte[]> files = build(manifest);
        files.put("pack.png", Files.readAllBytes(ROOT.resolve("pack.png")));
        assertEquals(List.of(), PackValidator.structure(files, manifest));
        files.put("pack.png", "not-a-png".getBytes(StandardCharsets.UTF_8));
        assertTrue(PackValidator.structure(files, manifest).stream().anyMatch(e -> e.contains("pack.png")));
    }

    private static void assertError(Map<String, Object> pack, String fragment) {
        PackFormatRules.Result result = PackFormatRules.evaluate(Map.of("pack", pack), PackFormatRules.Format.parse("97.1"));
        assertFalse(result.compatible());
        assertTrue(result.errors().stream().anyMatch(e -> e.contains(fragment)), fragment + " in " + result.errors());
    }
}
