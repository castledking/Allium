package codes.castled.allium.discord.bridge;

import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.chatshare.ChatShare.Item;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class InventoryRendererTest {
    @TempDir Path temp;

    @Test
    void playerListHandlesAnEmptyServerLatencyAndOverflowWithoutGrowingIndefinitely() throws Exception {
        InventoryRenderer renderer = new InventoryRenderer(null);
        Map<String, Integer> players = new LinkedHashMap<>();
        byte[] empty = renderer.playerList("Survival", players);
        assertNotNull(ImageIO.read(new ByteArrayInputStream(empty)));
        players.put("Player", 37);
        byte[] one = renderer.playerList("Survival", players);
        assertFalse(Arrays.equals(one, empty));
        players.put("Player", 314);
        assertFalse(Arrays.equals(one, renderer.playerList("Survival", players)));
        for (int i = 1; i <= 24; i++) players.put("Player" + i, i);
        byte[] overflow = renderer.playerList("Survival", players);
        players.put("Player24", 999);
        assertArrayEquals(overflow, renderer.playerList("Survival", players), "only the first 24 rows are drawn");
        for (int i = 25; i < 2000; i++) players.put("Player" + i, null);
        byte[] many = renderer.playerList("Survival", players);
        assertFalse(Arrays.equals(overflow, many), "total and overflow counts change");
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(many));
        assertEquals(ImageIO.read(new ByteArrayInputStream(overflow)).getHeight(), image.getHeight());
        assertTrue(image.getHeight() < 900);
    }

    @Test
    void mapsStorageHotbarArmorAndOffhandFromTheirRealSlotNumbers() throws Exception {
        List<Item> items = new ArrayList<>();
        for (int slot : new int[]{0, 8, 9, 17, 26, 35, 36, 37, 38, 39, 40}) {
            writePng(temp.resolve("assets/example/textures/item/slot" + slot + ".png"), color(slot));
            items.add(stack(slot, "example:slot" + slot));
        }
        InventoryRenderer renderer = new InventoryRenderer(temp);
        BufferedImage inv = image(renderer, "inv", items);
        // Sample only the centers of the flat-color test sprites, never font-dependent pixels.
        assertEquals(color(39), inv.getRGB(70, 140));
        assertEquals(color(36), inv.getRGB(370, 140));
        assertEquals(color(40), inv.getRGB(484, 140));
        assertEquals(color(9), inv.getRGB(70, 254));
        assertEquals(color(17), inv.getRGB(870, 254));
        assertEquals(color(35), inv.getRGB(870, 454));
        assertEquals(color(0), inv.getRGB(70, 568));
        assertEquals(color(8), inv.getRGB(870, 568));

        BufferedImage ender = image(renderer, "ender", items);
        assertEquals(color(0), ender.getRGB(70, 140));
        assertEquals(color(26), ender.getRGB(870, 340));
        BufferedImage armor = image(renderer, "armor", items);
        for (int i = 0; i < 4; i++) assertEquals(color(39-i), armor.getRGB(70+i*100, 140));
        assertEquals(color(40), image(renderer, "offhand", items).getRGB(97, 167));
        assertEquals(color(0), image(renderer, "item", items).getRGB(97, 167));
    }

    @Test
    void readsModdedBlockTexturesAndTheFirstAnimationFrameFromLocalArchives() throws Exception {
        for (String extension : new String[]{"zip", "jar"}) {
            Path pack = temp.resolve("custom." + extension);
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(pack))) {
                out.putNextEntry(new ZipEntry("assets/mod/textures/block/ore/silver.png"));
                out.write(png(16, 32, color(5)));
                out.closeEntry();
            }
            BufferedImage inv = image(new InventoryRenderer(pack), "ender",
                    Arrays.asList(stack(0, "mod:ore/silver"), stack(1, "mod:ore/silver")));
            assertEquals(color(5), inv.getRGB(70, 162));
            assertEquals(color(5), inv.getRGB(170, 162));
            Files.delete(pack);
        }
        Path assets = temp.resolve("assets");
        writePng(assets.resolve("minecraft/textures/item/apple.png"), color(6));
        assertEquals(color(6), image(new InventoryRenderer(assets), "ender",
                Collections.singletonList(stack(0, "apple"))).getRGB(70, 140));
    }

    @Test
    void layersServerOverridesOverClientModelsAndLegacyAliases() throws Exception {
        Path client = temp.resolve("vanilla"), custom = temp.resolve("pack");
        asset(client, "items/enchanted_golden_apple.json", """
                {"model":{"type":"minecraft:model","model":"minecraft:item/enchanted_golden_apple"}}
                """);
        asset(client, "models/item/enchanted_golden_apple.json", """
                {"parent":"item/generated","textures":{"layer0":"minecraft:item/golden_apple"}}
                """);
        asset(client, "models/item/fruit.json", """
                {"parent":"minecraft:item/fruit_template","textures":{"skin":"item/golden_apple"}}
                """);
        asset(client, "models/item/fruit_template.json", """
                {"textures":{"layer0":"#skin"}}
                """);
        writePng(client.resolve("assets/minecraft/textures/item/golden_apple.png"), color(1));
        writePng(custom.resolve("assets/minecraft/textures/item/golden_apple.png"), color(2));
        writePng(client.resolve("assets/minecraft/textures/item/apple.png"), color(3));
        Files.write(custom.resolve("assets/minecraft/textures/item/apple.png"), new byte[]{1, 2});
        var paths = new ArrayList<>(List.of(custom, client));
        InventoryRenderer renderer = InventoryRenderer.fromPacks(paths);
        Collections.reverse(paths);
        BufferedImage image = image(renderer, "ender", List.of(stack(0, "enchanted_golden_apple"),
                stack(1, "fruit"), stack(2, "apple")));
        assertEquals(color(2), image.getRGB(70, 140));
        assertEquals(color(2), image.getRGB(170, 140));
        assertEquals(color(3), image.getRGB(270, 140));
        assertEquals(color(1), image(InventoryRenderer.fromPacks(paths), "ender",
                List.of(stack(0, "fruit"))).getRGB(70, 140));
    }

    @Test
    void rendersTintedTransparentLayersInTheIdleGuiPose() throws Exception {
        asset(temp, "items/test.json", """
                {"model":{"type":"minecraft:select","property":"minecraft:display_context",
                  "cases":[{"when":["gui","ground"],"model":{"type":"minecraft:condition",
                    "on_false":{"type":"minecraft:model","model":"example:item/test",
                      "tints":[{"type":"minecraft:constant","value":16711680}]},
                    "on_true":{"type":"minecraft:model","model":"item/missing"}}}],
                  "fallback":{"type":"minecraft:model","model":"item/missing"}}}
                """);
        Path mod = temp.resolve("assets/example");
        Files.createDirectories(mod.resolve("models/item"));
        Files.writeString(mod.resolve("models/item/test.json"),
                "{\"textures\":{\"layer0\":\"example:item/base\",\"layer1\":\"example:item/border\"}}");
        writePng(mod.resolve("textures/item/base.png"), 0xffffffff);
        BufferedImage overlay = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        overlay.setRGB(8, 8, 0xff3366ff);
        ImageIO.write(overlay, "png", mod.resolve("textures/item/border.png").toFile());
        var image = image(new InventoryRenderer(temp), "ender", List.of(stack(0, "test")));
        assertEquals(0xffff0000, image.getRGB(69, 139));
        for (int x = 70; x < 74; x++) assertEquals(0xff3366ff, image.getRGB(x, 139));
        assertEquals(0xffff0000, image.getRGB(74, 139));
    }

    @Test
    void rendersBlockFacesFromParentBindingsWithoutFillingTheCorners() throws Exception {
        asset(temp, "items/machine.json", """
                {"model":{"type":"minecraft:model","model":"minecraft:block/machine"}}
                """);
        asset(temp, "models/block/machine.json", """
                {"parent":"block/template","textures":{"lid":"block/lid","side":"block/side","front":"block/front"}}
                """);
        asset(temp, "models/block/template.json", """
                {"parent":"block/cube","textures":{"up":"#lid","east":"#side","north":"#front"}}
                """);
        writePng(temp.resolve("assets/minecraft/textures/block/lid.png"), 0xffff0000);
        writePng(temp.resolve("assets/minecraft/textures/block/side.png"), 0xff00ff00);
        writePng(temp.resolve("assets/minecraft/textures/block/front.png"), 0xff0000ff);
        try (InventoryTextures textures = new InventoryTextures(temp)) {
            var image = textures.icon("machine");
            assertEquals(0, image.getRGB(1, 1));
            assertEquals(0xffff0000, image.getRGB(64, 32));
            assertEquals(0xff0000e0, image.getRGB(32, 70));
            assertEquals(0xff00b000, image.getRGB(96, 70));
        }
    }

    @Test
    void combinesTintedGrassAndUntintedDirtOnOneBlock() throws Exception {
        asset(temp, "items/grass_block.json", """
                {"model":{"model":"block/grass_block","tints":[{"type":"minecraft:grass"}]}}
                """);
        asset(temp, "models/block/grass_block.json", """
                {"textures":{"top":"block/top","side":"block/side","overlay":"block/overlay"}}
                """);
        Path folder = temp.resolve("assets/minecraft/textures/block");
        writePng(folder.resolve("top.png"), 0xffffffff);
        writePng(folder.resolve("side.png"), 0xffcc3300);
        BufferedImage overlay = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 8; y++) overlay.setRGB(x, y, 0xffffffff);
        }
        ImageIO.write(overlay, "png", folder.resolve("overlay.png").toFile());
        try (InventoryTextures textures = new InventoryTextures(temp)) {
            BufferedImage sprite = textures.icon("grass_block");
            assertEquals(0xff91bd59, sprite.getRGB(64, 32));
            assertTrue((sprite.getRGB(32, 60) & 255) > 0, "tinted grass overlay");
            assertEquals(0, sprite.getRGB(32, 92) & 255, "underlying dirt");
        }
    }

    @Test
    void cropsTheShieldAtlasForOldAndNewVersions() throws Exception {
        for (String root : List.of("entity", "entity/shield")) {
            Path folder = temp.resolve(root);
            asset(folder, "items/shield.json", """
                    {"model":{"type":"minecraft:special","base":"minecraft:item/shield",
                       "model":{"type":"minecraft:shield"}}}
                    """);
            asset(folder, "models/item/shield.json", """
                    {"textures":{"particle":"minecraft:block/oak_planks"}}
                    """);
            writePng(folder.resolve("assets/minecraft/textures/block/oak_planks.png"), color(4));
            Path atlas = folder.resolve("assets/minecraft/textures/" + root + "/shield_base_nopattern.png");
            Files.createDirectories(atlas.getParent());
            Files.write(atlas, png(64, 64, color(6)));
            try (InventoryTextures textures = new InventoryTextures(folder)) {
                BufferedImage image = textures.icon("shield");
                assertEquals(12, image.getWidth());
                assertEquals(22, image.getHeight());
                assertEquals(color(6), image.getRGB(6, 11));
            }
        }
    }

    @Test
    void cyclicMalformedOrUnsafeDefinitionsFallBackToUsablePacks() throws Exception {
        Path custom = temp.resolve("pack"), client = temp.resolve("client");
        asset(custom, "items/loop.json", "[".repeat(5000) + "]".repeat(5000));
        asset(custom, "models/item/loop.json", """
                {"parent":"item/cycle","textures":{"layer0":"#cycle","layer1":"item/../../secret"}}
                """);
        asset(custom, "models/item/cycle.json", """
                {"parent":"item/loop","textures":{"cycle":"#layer0"}}
                """);
        writePng(custom.resolve("assets/minecraft/secret.png"), color(1));
        writePng(client.resolve("assets/minecraft/textures/item/loop.png"), color(2));
        try (InventoryTextures textures = new InventoryTextures(List.of(custom, client))) {
            assertEquals(color(2), textures.icon("loop").getRGB(0, 0));
        }
    }

    @Test
    void distinguishesCountsDurabilityAndEnchantmentsWithoutAnAssetPack() throws Exception {
        InventoryRenderer renderer = new InventoryRenderer(null);
        Item plain = new Item(0, "diamond_sword", "Blaze", 1, 50, 100, false);
        Item enchanted = new Item(0, "diamond_sword", "Blaze", 1, 95, 100, true);
        BufferedImage a = image(renderer, "ender", Collections.singletonList(plain));
        BufferedImage b = image(renderer, "ender", Collections.singletonList(enchanted));
        assertNotEquals(a.getRGB(25, 140), b.getRGB(25, 140), "enchanted border");
        assertNotEquals(a.getRGB(56, 177), b.getRGB(56, 177), "different durability");
        byte[] fallback = renderer.render(share("ender", stack(0, "mod:copper_apple")));
        assertFalse(Arrays.equals(fallback, renderer.render(share("ender", stack(0, "mod:iron_apple")))));
        assertFalse(Arrays.equals(fallback, renderer.render(share("ender",
                new Item(0, "mod:copper_apple", "", 64, 0, 0, false)))));
        for (String type : new String[]{"item", "offhand", "inv", "ender", "armor"}) {
            assertNotNull(image(renderer, type, Collections.emptyList()));
        }
    }

    @Test
    void malformedTexturesBadIdsAndExtremeValuesDegradeToBoundedPreviews() throws Exception {
        Path assets = Files.createDirectories(temp.resolve("textures"));
        writePng(temp.resolve("private.png"), color(7));
        Files.write(assets.resolve("broken.png"), new byte[]{42, 2});
        Files.write(assets.resolve("huge.png"), png(513, 1, color(8)));
        for (String id : new String[]{"../private", "minecraft:../private", "minecraft:/absolute", "abc:..\\trick",
                "mod:ore//silver", "mod:ore/./gold", "https://example.org/foo"}) {
            assertEquals("", InventoryTextures.key(id), id);
        }
        try (InventoryTextures textures = new InventoryTextures(assets)) {
            assertNull(textures.icon("broken"));
            assertNull(textures.icon("huge"));
            assertNull(textures.icon("minecraft:../private"));
        }
        Item excessive = new Item(0, "minecraft:../private", "§a\n\u202eAn unusual item",
                Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE, true);
        ChatShare bad = new ChatShare("Player", "inv", Arrays.asList(null, excessive,
                stack(Integer.MAX_VALUE, "minecraft:apple"), stack(-1, "diamond")));
        assertArrayEquals(new InventoryRenderer(null).render(share("inv", excessive)),
                new InventoryRenderer(assets).render(bad));
        assertArrayEquals(new InventoryRenderer(null).render(bad),
                new InventoryRenderer(assets.resolve("broken.png")).render(bad));
    }

    @Test
    void rejectsSymlinksOutsideTheProvidedPack() throws Exception {
        Path assets = Files.createDirectories(temp.resolve("assets"));
        Path outside = temp.resolve("external.png");
        writePng(outside, color(0));
        try {
            Files.createSymbolicLink(assets.resolve("test.png"), outside);
        } catch (UnsupportedOperationException | IOException unavailable) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symlinks unavailable");
        }
        try (InventoryTextures textures = new InventoryTextures(assets)) {
            assertNull(textures.icon("test"));
        }
    }

    private static Item stack(int slot, String id) {
        return new Item(slot, id, "", 1, 0, 0, false);
    }

    private static ChatShare share(String type, Item item) {
        return new ChatShare("Player", type, Collections.singletonList(item));
    }

    private static BufferedImage image(InventoryRenderer renderer, String type, List<Item> items) throws IOException {
        byte[] png = renderer.render(new ChatShare("Player", type, items));
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(image);
        assertTrue(image.getWidth() <= 1024 && image.getHeight() <= 768);
        return image;
    }

    private static int color(int slot) {
        return 0xff14ce00 | slot;
    }

    private static void writePng(Path file, int color) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, png(16, 16, color));
    }

    private static void asset(Path pack, String name, String json) throws IOException {
        Path file = pack.resolve("assets/minecraft/" + name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, json);
    }

    private static byte[] png(int w, int h, int color) throws IOException {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) image.setRGB(x, y, y < w ? color : 0xffff0000);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
