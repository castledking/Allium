package codes.castled.curios;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class LegacyResourcePackTest {
    @Test
    void resolvesStoredCardAndRelicModelsUsingTheBundledTextures() throws IOException {
        try (var pack = new ZipFile(System.getProperty("curios.resourcePack"))) {
            assertEquals(180, pack.stream().filter(entry -> entry.getName().startsWith("assets/nexo/items/")
                    && entry.getName().endsWith("_trading_card.json")).count());
            assertEquals(10, pack.stream().filter(entry -> entry.getName().startsWith("assets/antiquities/items/")).count());
            assertModel(pack, "nexo", "zombie_trading_card", "curios:item/card_zombie_simple", "curios:item/card/vanilla/zombie");
            assertModel(pack, "nexo", "elite_enderman_trading_card", "curios:item/card_enderman_elite", "curios:item/card/vanilla/enderman");
            assertModel(pack, "nexo", "fabled_allay_trading_card", "curios:item/card_allay_fabled", "curios:item/card/vanilla/fabled_allay");
            assertModel(pack, "antiquities", "witchs_brewstone", "curios:item/witchs_brewstone", "curios:item/relic/witchs_brewstone");
            assertModel(pack, "antiquities", "heart_of_village", "curios:item/heart_of_village", "minecraft:item/heart_of_the_sea");
        }
    }

    @Test
    void resolvesTheLegacyFontAndTooltipStylesAlreadyStoredOnCards() throws IOException {
        try (var pack = new ZipFile(System.getProperty("curios.resourcePack"))) {
            var font = json(pack, "assets/sf/font/card_frame.json");
            assertEquals(json(pack, "assets/curios/font/card_frame.json"), font);
            for (var provider : font.getAsJsonArray("providers")) {
                var file = provider.getAsJsonObject().get("file");
                if (file != null) assertNotNull(pack.getEntry(asset("textures", file.getAsString(), "")));
            }
            for (String sprite : new String[]{"card_background.png", "card_frame.png", "card_legendary_17_frame.png.mcmeta"}) {
                String path = "textures/gui/sprites/tooltip/" + sprite;
                assertNotNull(pack.getEntry("assets/sf/" + path), path);
                try (var old = pack.getInputStream(pack.getEntry("assets/sf/" + path));
                     var current = pack.getInputStream(pack.getEntry("assets/curios/" + path))) {
                    assertArrayEquals(current.readAllBytes(), old.readAllBytes(), path);
                }
            }
        }
    }

    @Test
    void keepsNativePlushieBordersOutOfTheTooltipTextArea() throws IOException {
        try (var pack = new ZipFile(System.getProperty("curios.resourcePack"))) {
            for (String style : new String[]{"simple", "fabled"}) {
                String path = "assets/curios/textures/gui/sprites/tooltip/" + style + "_background.png";
                var scaling = json(pack, path + ".mcmeta").getAsJsonObject("gui").getAsJsonObject("scaling");
                assertEquals("nine_slice", scaling.get("type").getAsString());
                try (var stream = pack.getInputStream(pack.getEntry(path))) {
                    var image = ImageIO.read(stream);
                    int width = scaling.get("width").getAsInt();
                    int height = scaling.get("height").getAsInt();
                    var border = scaling.getAsJsonObject("border");
                    assertEquals(12, border.get("top").getAsInt());
                    assertEquals(12, border.get("bottom").getAsInt());
                    int left = border.get("left").getAsInt() * image.getWidth() / width;
                    int top = border.get("top").getAsInt() * image.getHeight() / height;
                    int right = image.getWidth() - border.get("right").getAsInt() * image.getWidth() / width;
                    int bottom = image.getHeight() - border.get("bottom").getAsInt() * image.getHeight() / height;
                    for (int x = 0; x < 3; x++) {
                        assertEquals(0, image.getRGB(x, 0), path);
                    }
                    int fill = image.getRGB(left, top);
                    for (int y = top; y < bottom; y++) {
                        for (int x = left; x < right; x++) {
                            assertEquals(fill, image.getRGB(x, y), path);
                        }
                    }
                }
            }
        }
    }

    private static void assertModel(ZipFile pack, String namespace, String id, String model, String texture) throws IOException {
        var definition = json(pack, asset("items", namespace + ":" + id, ".json")).getAsJsonObject("model");
        assertEquals("minecraft:model", definition.get("type").getAsString());
        assertEquals(model, definition.get("model").getAsString());
        assertEquals(texture, json(pack, asset("models", model, ".json"))
                .getAsJsonObject("textures").get("layer0").getAsString());
        if (texture.startsWith("curios:")) assertNotNull(pack.getEntry(asset("textures", texture, ".png")));
    }

    private static String asset(String dir, String key, String extension) {
        String[] parts = key.split(":", 2);
        return "assets/" + parts[0] + "/" + dir + "/" + parts[1] + extension;
    }

    private static JsonObject json(ZipFile pack, String path) throws IOException {
        var entry = pack.getEntry(path);
        assertNotNull(entry, path);
        try (var reader = new InputStreamReader(pack.getInputStream(entry), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }
}
