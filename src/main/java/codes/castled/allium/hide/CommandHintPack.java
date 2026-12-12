package codes.castled.allium.hide;

import codes.castled.allium.portable.ConfigLayout;
import codes.castled.allium.PluginStart;
import codes.castled.allium.pack.CommandHintAssets;
import codes.castled.allium.pack.PackMerger;
import codes.castled.allium.text.*;
import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Client language override only. It is merged/exported, never offered as a replacement asset pack. */
public final class CommandHintPack {
    public static final String FILE="Allium_unknown_command_resource_pack.zip";
    private CommandHintPack(){}
    public static String languageText(String raw){
        var glyphs=new ArrayList<FormattedText.StyledGlyph>();for(var g:TextFormatter.parse(raw).glyphs()){
            char color=g.legacyColorChar();if(g.rgb()!=-1){long distance=Long.MAX_VALUE;for(char c:"0123456789abcdef".toCharArray()){
                int rgb=TextFormatter.legacyColorRgb(c),dr=(g.rgb()>>16&255)-(rgb>>16&255),dg=(g.rgb()>>8&255)-(rgb>>8&255),db=(g.rgb()&255)-(rgb&255);long d=(long)dr*dr+(long)dg*dg+(long)db*db;
                if(d<distance){distance=d;color=c;}
            }}glyphs.add(new FormattedText.StyledGlyph(g.codePoint(),-1,color,g.decorations()));
        }return new FormattedText(glyphs).toLegacy().replace("%","%%");
    }
    /** Reads the same hint used by the hide module without depending on module startup. */
    public static String configured(PluginStart plugin) throws IOException, org.bukkit.configuration.InvalidConfigurationException {
        if (!plugin.getConfig().getBoolean("modules.hide", true)) return "";
        var file = ConfigLayout.featureFile(plugin.getDataFolder().toPath(), "hide.yml").toFile();
        var config = new org.bukkit.configuration.file.YamlConfiguration();
        if (file.isFile()) config.load(file);
        else try (var in = plugin.getResource(ConfigLayout.path("hide.yml"))) {
            if (in == null) return "";
            config.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return config.getBoolean("settings.enabled", false)
                ? config.getString("settings.unknown-command-completion-help-message", "") : "";
    }

    public static byte[] merge(byte[] pack, String text) throws IOException {
        if (text.length() > 4096) throw new IllegalArgumentException("command hint too long");
        return PackMerger.setTranslations(pack, CommandHintAssets.PATHS, CommandHintAssets.KEY,
                text.isEmpty() ? null : languageText(text));
    }

    public static void cleanup(PluginStart plugin, Path mixer) throws IOException {
        Path generated = plugin.getDataFolder().toPath().resolve("generated");
        cleanup(generated, mixer);
    }

    static void cleanup(Path generated, Path mixer) throws IOException {
        if (Files.isDirectory(generated, LinkOption.NOFOLLOW_LINKS)) {
            removeOwned(generated.resolve(FILE));
            try { Files.delete(generated); } catch (DirectoryNotEmptyException preserved) { }
        }
        if (mixer != null && !Files.isSymbolicLink(mixer)) removeOwned(mixer.resolve(FILE));
    }

    private static void removeOwned(Path file) throws IOException {
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && owned(file)) Files.delete(file);
    }
    static boolean owned(Path file) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) > 2_000_000) return false;
        try (var zip = new ZipFile(file.toFile())) {
            var meta = zip.getEntry("pack.mcmeta");
            if (meta == null) return false;
            var document = readObject(zip, meta);
            if (document.has("allium-command-hints")) return document.get("allium-command-hints").getAsInt() == 1;

            // Older helper exports had no ownership marker. Match the old description and require
            // every asset to be a locale file containing just Allium's hint.
            if (!(document.get("pack") instanceof JsonObject pack)
                    || !new JsonPrimitive("Allium unknown-command helper text").equals(pack.get("description"))) return false;
            var entries = zip.entries();
            boolean foundHint = false;
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.getName().equals("pack.mcmeta")) continue;
                if (!CommandHintAssets.PATHS.contains(entry.getName())) return false;
                var language = readObject(zip, entry);
                if (language.size() != 1 || !(language.get(CommandHintAssets.KEY) instanceof JsonPrimitive hint) || !hint.isString()) {
                    return false;
                }
                foundHint = true;
            }
            return foundHint;
        } catch (JsonParseException | IllegalStateException | NumberFormatException | ZipException invalid) {
            return false;
        }
    }

    private static JsonObject readObject(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] bytes = in.readNBytes(16_385);
            if (bytes.length > 16_384) throw new ZipException("Oversized command hint entry");
            return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
