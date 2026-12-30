package codes.castled.allium.discord.bridge;

import codes.castled.allium.pack.Json;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageReadParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Local, layered Minecraft resources. A render owns all open archives and never extracts their contents. */
final class InventoryTextures implements AutoCloseable {
    private static final Pattern KEY = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final int MAX_PNG = 1 << 20, MAX_JSON = 64 << 10, MAX_DEPTH = 16;
    private final List<Pack> packs = new ArrayList<>();
    private final Map<String, BufferedImage> icons = new HashMap<>();
    private final Map<String, BufferedImage> sprites = new HashMap<>();
    private int bytesLeft = 8 * MAX_PNG, pixelsLeft = 8 << 20, filesLeft = 512;

    InventoryTextures(Path source) {
        this(source == null ? List.of() : List.of(source));
    }

    InventoryTextures(List<Path> paths) {
        for (Path path : paths.subList(0, Math.min(8, paths.size()))) {
            try {
                Path root = path.toRealPath();
                if (Files.isDirectory(root)) packs.add(new Pack(root, null));
                else if (Files.isRegularFile(root) && Files.size(root) <= (256L << 20))
                    packs.add(new Pack(null, new ZipFile(root.toFile())));
            } catch (IOException | RuntimeException ignored) {
                // Missing or malformed overrides do not disable lower priority packs.
            }
        }
    }

    static String key(String id) {
        if (id == null || id.isEmpty() || id.length() > 128) return "";
        String key = (id.indexOf(':') < 0 ? "minecraft:" + id : id).toLowerCase(Locale.ROOT);
        if (!KEY.matcher(key).matches() || key.contains("..") || key.startsWith(".") || key.contains(":.")
                || key.contains(":/") || key.contains("/.") || key.contains("//") || key.endsWith("/")) return "";
        return key;
    }

    BufferedImage icon(String raw) {
        String id = key(raw);
        if (packs.isEmpty() || id.isEmpty()) return null;
        if (!icons.containsKey(id)) icons.put(id, lookup(id));
        return icons.get(id);
    }

    BufferedImage emptySlot(String slot) {
        BufferedImage icon = texture("gui/sprites/container/slot/" + slot);
        return icon != null ? icon : texture("item/empty_armor_slot_" + slot);
    }

    private BufferedImage lookup(String id) {
        String item = id.replace(":", ":item/"), block = id.replace(":", ":block/");
        for (Pack pack : packs) {
            // Since 1.21.4 the item definition picks a model. Older packs start at models/item.
            Map<?, ?> definition = guiModel(json(pack, "items", id).get("model"));
            String target = key(string(definition.get("model")));
            if (target.isEmpty()) target = key(string(definition.get("base")));
            if (!target.isEmpty()) {
                BufferedImage result = renderModel(id, target, definition, model(target));
                if (result != null) return result;
            }
            Map<?, ?> legacy = json(pack, "models", item);
            if (!legacy.isEmpty()) {
                BufferedImage result = renderModel(id, item, Map.of(), legacy);
                if (result != null) return result;
            }
            BufferedImage direct = png(pack, item);
            if (direct == null) direct = png(pack, id.replace(":", ":items/"));
            if (direct == null && pack.root != null) direct = png(pack, id);
            if (direct != null) return direct;
            Map<?, ?> cube = json(pack, "models", block);
            if (!cube.isEmpty()) {
                BufferedImage result = renderModel(id, block, Map.of(), cube);
                if (result != null) return result;
            }
        }
        BufferedImage image = special(id, Map.of());
        if (image == null) image = texture(block);
        if (image == null) image = texture(id.replace(":", ":blocks/"));
        return image;
    }

    private static String string(Object value) { return value instanceof String s ? s : ""; }
    private static Map<?, ?> map(Object value) { return value instanceof Map<?, ?> m ? m : Map.of(); }
    private static List<?> list(Object value) { return value instanceof List<?> l ? l : List.of(); }

    /** Pick the GUI pose and the default, idle state for properties absent from an inventory snapshot. */
    private static Map<?, ?> guiModel(Object value) {
        for (int depth = 0; depth < MAX_DEPTH; depth++) {
            Map<?, ?> node = map(value);
            if (node.get("model") instanceof String || node.get("base") instanceof String) return node;
            if (node.isEmpty()) break;
            value = node.get("fallback");
            if (string(node.get("property")).endsWith("display_context")) {
                for (Object entry : list(node.get("cases"))) {
                    Object when = map(entry).get("when");
                    if ("gui".equals(when) || list(when).contains("gui")) {
                        value = map(entry).get("model");
                        break;
                    }
                }
            }
            if (value == null) value = node.get("on_false");
            if (value == null && !list(node.get("entries")).isEmpty())
                value = map(list(node.get("entries")).get(0)).get("model");
            if (value == null && !list(node.get("models")).isEmpty()) value = list(node.get("models")).get(0);
        }
        return Map.of();
    }

    private Map<?, ?> model(String id) {
        for (Pack pack : packs) {
            Map<?, ?> model = json(pack, "models", id);
            if (!model.isEmpty()) return model;
        }
        return Map.of();
    }

    private BufferedImage renderModel(String id, String target, Map<?, ?> definition, Map<?, ?> model) {
        Map<String, String> names = new HashMap<>();
        Set<String> seen = new HashSet<>();
        String parent = target;
        while (!model.isEmpty() && seen.size() < MAX_DEPTH && seen.add(parent)) {
            map(model.get("textures")).forEach((name, path) -> {
                if (name instanceof String s && path instanceof String p) names.putIfAbsent(s, p);
            });
            parent = key(string(model.get("parent")));
            if (parent.isEmpty() || parent.startsWith("minecraft:builtin/") || seen.contains(parent)) break;
            model = model(parent);
        }
        BufferedImage sprite = null;
        for (int i = 0; i < 5; i++) {
            BufferedImage layer = face(names, "layer" + i);
            if (layer == null) continue;
            sprite = over(sprite, tint(layer, tintColor(definition, i, id)));
        }
        if (sprite != null) return sprite;
        if (target.contains(":item/")) {
            BufferedImage direct = texture(target);
            if (direct != null) return direct;
        }
        BufferedImage special = special(id, map(definition.get("model")));
        if (special != null) return special;
        BufferedImage top = face(names, "up", "top", "end", "all");
        BufferedImage side = face(names, "east", "side", "west", "all");
        BufferedImage front = face(names, "front", "north", "south");
        if (side == null) side = front;
        if (top != null && side != null) {
            int color = tintColor(definition, 0, id);
            BufferedImage overlay = face(names, "overlay");
            top = tint(top, color);
            if (overlay != null) {
                side = over(side, tint(overlay, color));
                front = null;
            } else {
                side = tint(side, color);
                front = tint(front, color);
            }
            return cube(top, side, front == null ? side : front, seen.contains("minecraft:block/slab"));
        }
        if (top != null) return top;
        if (side != null) return side;
        BufferedImage flat = face(names, "cross", "texture", "plant", "particle", "bottom");
        if (flat != null) return tint(flat, tintColor(definition, 0, id));
        return texture(target);
    }

    private BufferedImage face(Map<String, String> names, String... options) {
        for (String option : options) {
            String path = names.get(option);
            for (int i = 0; i < MAX_DEPTH && path != null && path.startsWith("#"); i++) path = names.get(path.substring(1));
            if (path != null && !path.startsWith("#")) {
                BufferedImage result = texture(path);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static int tintColor(Map<?, ?> definition, int layer, String id) {
        List<?> tints = list(definition.get("tints"));
        if (layer < tints.size()) {
            Map<?, ?> tint = map(tints.get(layer));
            if (tint.get("value") instanceof Number color) return color.intValue();
            if (tint.get("default") instanceof Number color) return color.intValue();
            if (string(tint.get("type")).endsWith("grass")) return 0x91bd59;
        }
        if (layer == 0 && definition.isEmpty()) {
            if (id.equals("minecraft:grass_block")) return 0x91bd59;
            if (id.endsWith("_leaves") && !id.contains("cherry") && !id.contains("azalea")) return 0x77ab2f;
            if (id.startsWith("minecraft:leather_")) return 0xa06540;
            if (id.endsWith("potion")) return 0x385dc6;
        }
        return 0xffffff;
    }

    private static BufferedImage tint(BufferedImage source, int color) {
        if (source == null || (color & 0xffffff) == 0xffffff) return source;
        BufferedImage image = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++)
            for (int x = 0; x < image.getWidth(); x++) image.setRGB(x, y, multiply(source.getRGB(x, y), color));
        return image;
    }

    private static int multiply(int argb, int color) {
        int r = (argb >> 16 & 255) * (color >> 16 & 255) / 255;
        int g = (argb >> 8 & 255) * (color >> 8 & 255) / 255;
        int b = (argb & 255) * (color & 255) / 255;
        return (argb & 0xff000000) | (r << 16) | (g << 8) | b;
    }

    private static BufferedImage over(BufferedImage base, BufferedImage layer) {
        if (base == null) return layer;
        int w = Math.max(base.getWidth(), layer.getWidth()), h = Math.max(base.getHeight(), layer.getHeight());
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            g.drawImage(base, 0, 0, w, h, null);
            g.drawImage(layer, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return image;
    }

    /** Inverse-map the three faces onto pixel centers, avoiding seams along shared edges. */
    private static BufferedImage cube(BufferedImage top, BufferedImage side, BufferedImage front, boolean slab) {
        int height = slab ? 96 : 128;
        BufferedImage image = new BufferedImage(128, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < 128; x++) {
                double dx = (x + 0.5) / 64 - 1, dy = (y + 0.5) / 64;
                double v = dy - 1 + Math.abs(dx) / 2;
                if (dy < Math.abs(dx) / 2 || v >= (slab ? 0.5 : 1)) continue;
                if (v < 0) image.setRGB(x, y, sample(top, dy + dx / 2, dy - dx / 2));
                else if (dx < 0) image.setRGB(x, y, multiply(sample(front, dx + 1, v), 0xe0e0e0));
                else image.setRGB(x, y, multiply(sample(side, dx, v), 0xb0b0b0));
            }
        }
        return image;
    }

    private static int sample(BufferedImage image, double u, double v) {
        return image.getRGB((int) (image.getWidth() * u), (int) (image.getHeight() * v));
    }

    /** Entity-backed items use UV regions in the local atlas instead of a generated item sprite. */
    private BufferedImage special(String id, Map<?, ?> model) {
        if (!id.startsWith("minecraft:")) return null;
        String name = id.substring(10);
        String type = string(model.get("type"));
        if (name.equals("shield") || type.equals("minecraft:shield")) {
            for (String file : List.of("entity/shield/shield_base_nopattern", "entity/shield_base_nopattern",
                    "entity/shield/shield_base", "entity/shield_base")) {
                BufferedImage atlas = texture(file);
                if (atlas != null) return crop(atlas, 1, 1, 12, 22);
            }
        }
        if (name.endsWith("shulker_box")) {
            String color = name.equals("shulker_box") ? "" : "_" + name.replace("_shulker_box", "");
            BufferedImage atlas = texture("entity/shulker/shulker" + color);
            if (atlas != null) {
                BufferedImage face = crop(atlas, 16, 16, 16, 16);
                return cube(crop(atlas, 16, 0, 16, 16), face, face, false);
            }
        }
        String chest = switch (name) {
            case "chest" -> "normal";
            case "ender_chest" -> "ender";
            case "trapped_chest" -> "trapped";
            default -> type.equals("minecraft:chest") ? string(model.get("texture")).replace("minecraft:", "") : "";
        };
        if (!chest.isEmpty()) {
            BufferedImage atlas = texture("entity/chest/" + chest);
            if (atlas != null) {
                BufferedImage top = crop(atlas, 14, 0, 14, 14);
                return cube(top, chestFace(atlas, false), chestFace(atlas, true), false);
            }
        }
        return null;
    }

    private static BufferedImage chestFace(BufferedImage atlas, boolean latch) {
        int size = Math.max(14, 14 * atlas.getWidth() / 64);
        BufferedImage face = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = face.createGraphics();
        try {
            int x = latch ? 14 : 0, lid = 5 * size / 14;
            g.drawImage(crop(atlas, x, 14, 14, 5), 0, lid, size, -lid, null);
            g.drawImage(crop(atlas, x, 33, 14, 9), 0, size, size, lid - size, null);
            if (latch) g.drawImage(crop(atlas, 1, 1, 2, 4), 6 * size / 14, 3 * size / 14, size / 7, 2 * size / 7, null);
        } finally {
            g.dispose();
        }
        return face;
    }

    private static BufferedImage crop(BufferedImage image, int x, int y, int w, int h) {
        return image.getSubimage(x * image.getWidth() / 64, y * image.getHeight() / 64,
                Math.max(1, w * image.getWidth() / 64), Math.max(1, h * image.getHeight() / 64));
    }

    private BufferedImage texture(String raw) {
        String id = key(raw);
        if (id.isEmpty()) return null;
        if (!sprites.containsKey(id)) {
            BufferedImage result = null;
            for (Pack pack : packs) {
                result = png(pack, id);
                if (result != null) break;
            }
            sprites.put(id, result);
        }
        return sprites.get(id);
    }

    private BufferedImage png(Pack pack, String id) {
        byte[] bytes = resource(pack, "textures", id, ".png", MAX_PNG);
        if (bytes == null) return null;
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("png");
        if (!readers.hasNext()) return null;
        ImageReader reader = readers.next();
        try (MemoryCacheImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(input, true, true);
            int width = reader.getWidth(0), height = reader.getHeight(0);
            if (width < 1 || height < 1 || width > 512 || height > 2048 || width * height > pixelsLeft) return null;
            pixelsLeft -= width * height;
            ImageReadParam parameters = reader.getDefaultReadParam();
            // Animated textures store consecutive frames vertically. Show only the first one.
            if (height > width && height % width == 0) parameters.setSourceRegion(new Rectangle(0, 0, width, width));
            return reader.read(0, parameters);
        } catch (IOException | RuntimeException ignored) {
            return null;
        } finally {
            reader.dispose();
        }
    }

    private Map<?, ?> json(Pack pack, String folder, String id) {
        byte[] bytes = resource(pack, folder, id, ".json", MAX_JSON);
        if (bytes == null) return Map.of();
        // The shared JSON parser is recursive. Reject excessive nesting before invoking it.
        int depth = 0;
        boolean quoted = false;
        for (int i = 0; i < bytes.length; i++) {
            int c = bytes[i];
            if (quoted && c == '\\') i++;
            else if (c == '"') quoted = !quoted;
            else if (!quoted && (c == '{' || c == '[') && ++depth > 64) return Map.of();
            else if (!quoted && (c == '}' || c == ']')) depth--;
        }
        try {
            return Json.parseObject(new String(bytes, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException ignored) {
            return Map.of();
        }
    }

    private byte[] resource(Pack pack, String folder, String id, String suffix, int max) {
        int colon = id.indexOf(':');
        String namespace = id.substring(0, colon), path = id.substring(colon + 1) + suffix;
        String entry = namespace + "/" + folder + "/" + path;
        byte[] bytes = read(pack, "assets/" + entry, max);
        if (bytes == null && pack.root != null) {
            bytes = read(pack, entry, max); // The supplied directory itself may be the assets root.
            if (bytes == null && namespace.equals("minecraft")) bytes = read(pack, folder + "/" + path, max);
            if (bytes == null && folder.equals("textures")) {
                bytes = read(pack, namespace + "/" + path, max);
                if (bytes == null && namespace.equals("minecraft")) bytes = read(pack, path, max);
            }
        }
        return bytes;
    }

    private byte[] read(Pack pack, String name, int max) {
        if (bytesLeft <= 0 || filesLeft <= 0) return null;
        int limit = Math.min(bytesLeft, max);
        try (InputStream stream = pack.open(name, limit)) {
            if (stream == null) return null;
            filesLeft--;
            byte[] bytes = stream.readNBytes(limit + 1);
            bytesLeft -= bytes.length;
            return bytes.length > limit ? null : bytes;
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private record Pack(Path root, ZipFile archive) {
        InputStream open(String name, int limit) throws IOException {
            if (archive != null) {
                ZipEntry entry = archive.getEntry(name);
                if (entry == null || entry.isDirectory() || entry.getSize() > limit || entry.getCompressedSize() > limit) return null;
                return archive.getInputStream(entry);
            }
            Path candidate = root.resolve(name).normalize();
            if (!candidate.startsWith(root) || !Files.isRegularFile(candidate)) return null;
            Path file = candidate.toRealPath();
            if (!file.startsWith(root) || Files.size(file) > limit) return null;
            return Files.newInputStream(file);
        }
    }

    @Override public void close() {
        for (Pack pack : packs) {
            if (pack.archive != null) {
                try { pack.archive.close(); } catch (IOException ignored) { }
            }
        }
    }
}
