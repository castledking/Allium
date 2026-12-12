package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativePlayerInfo;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static codes.castled.allium.brigadier.NativeCommands.requirePlayer;
import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /rename} and {@code /lore} on native Fabric and NeoForge, for operators (permission level 2)
 * as on Bukkit. Text takes {@code &} colour codes; the limits match the Paper plugin's.
 */
public final class NativeItemCommands {
    static final int MAX_NAME_LENGTH = 64;
    static final int MAX_LORE_LENGTH = 100;
    static final int MAX_LORE_LINES = 32;
    /** {@code /lore copy}: each player's copied lines, until they leave or the server stops. */
    private static final Map<UUID, List<String>> CLIPBOARD = new ConcurrentHashMap<UUID, List<String>>();

    private NativeItemCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform) {
        LiteralArgumentBuilder<S> rename = LiteralArgumentBuilder.<S>literal("allium:rename")
                .requires(platform.gamemasterRequirement())
                .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.greedyString())
                        .executes(ctx -> rename(platform, ctx.getSource(), StringArgumentType.getString(ctx, "name"))));
        NativeCommandTree.register(dispatcher, rename, "rename", "itemname", "iname", "itemrename", "irename");

        LiteralArgumentBuilder<S> lore = LiteralArgumentBuilder.<S>literal("allium:lore")
                .requires(platform.gamemasterRequirement())
                .then(LiteralArgumentBuilder.<S>literal("add")
                        .then(RequiredArgumentBuilder.<S, String>argument("text", StringArgumentType.greedyString())
                                .executes(ctx -> lore(platform, ctx.getSource(), "add", null, StringArgumentType.getString(ctx, "text")))))
                .then(lineEdit(platform, "set"))
                .then(lineEdit(platform, "insert"))
                .then(LiteralArgumentBuilder.<S>literal("remove")
                        .then(RequiredArgumentBuilder.<S, String>argument("line", StringArgumentType.word())
                                .executes(ctx -> lore(platform, ctx.getSource(), "remove", StringArgumentType.getString(ctx, "line"), null))))
                .then(LiteralArgumentBuilder.<S>literal("clear").executes(ctx -> lore(platform, ctx.getSource(), "clear", null, null)))
                .then(LiteralArgumentBuilder.<S>literal("copy").executes(ctx -> lore(platform, ctx.getSource(), "copy", null, null)))
                .then(LiteralArgumentBuilder.<S>literal("paste").executes(ctx -> lore(platform, ctx.getSource(), "paste", null, null)));
        NativeCommandTree.register(dispatcher, lore, "lore", "itemlore", "ilore");
    }

    private static <S, P> LiteralArgumentBuilder<S> lineEdit(NativePlatform<S, P> platform, String action) {
        return LiteralArgumentBuilder.<S>literal(action)
                .then(RequiredArgumentBuilder.<S, String>argument("line", StringArgumentType.word())
                        .then(RequiredArgumentBuilder.<S, String>argument("text", StringArgumentType.greedyString())
                                .executes(ctx -> lore(platform, ctx.getSource(), action, StringArgumentType.getString(ctx, "line"),
                                        StringArgumentType.getString(ctx, "text")))));
    }

    /** Forgets a player's copied lore when they leave. */
    public static void forget(UUID player) {
        CLIPBOARD.remove(player);
    }

    // -- /rename <name|clear> ---------------------------------------------------------------------

    private static <S, P> int rename(NativePlatform<S, P> platform, S source, String raw) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        String item = platform.heldItemName(player);
        if (item == null) return holdItem(platform, source);
        if (raw.trim().equalsIgnoreCase("clear")) {
            if (platform.heldCustomName(player) == null) {
                say(platform, source, "utility.rename-nothing", "{prefix} &7Your &f{item} &7has no custom name.", "{item}", item);
                return 0;
            }
            if (!platform.setHeldCustomName(player, null)) return unsupported(platform, source);
            say(platform, source, "utility.rename-cleared", "{prefix} &aRemoved the custom name; it is a &f{item} &aagain.",
                    "{item}", platform.heldItemName(player));
            return 1;
        }
        String name = NativePlayerInfo.translateColorCodes(raw);
        if (visibleLength(name) > MAX_NAME_LENGTH) {
            say(platform, source, "utility.rename-too-long", "{prefix} &cNames can be at most &f{max} &ccharacters long.",
                    "{max}", Integer.toString(MAX_NAME_LENGTH));
            return 0;
        }
        if (!platform.setHeldCustomName(player, name)) return unsupported(platform, source);
        say(platform, source, "utility.rename-set", "{prefix} &aRenamed &f{item} &ato &f{name}&a.",
                "{item}", item, "{name}", strip(name));
        return 1;
    }

    // -- /lore ------------------------------------------------------------------------------------

    private static <S, P> int lore(NativePlatform<S, P> platform, S source, String action, String rawLine, String rawText) {
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        String item = platform.heldItemName(player);
        if (item == null) return holdItem(platform, source);
        List<String> lines = platform.heldLore(player);
        if (lines == null) return unsupported(platform, source);
        lines = new ArrayList<String>(lines);
        UUID id = platform.id(player);
        if (action.equals("clear") || action.equals("copy")) {
            if (lines.isEmpty()) {
                say(platform, source, "utility.lore-none", "{prefix} &7Your &f{item} &7has no lore.", "{item}", item);
                return 0;
            }
            if (action.equals("copy")) {
                CLIPBOARD.put(id, lines);
                say(platform, source, "utility.lore-copied", "{prefix} &aCopied &f{count} &alore line(s) from your &f{item}&a.",
                        "{count}", Integer.toString(lines.size()), "{item}", item);
                return 1;
            }
            if (!platform.setHeldLore(player, new ArrayList<String>())) return unsupported(platform, source);
            say(platform, source, "utility.lore-cleared", "{prefix} &aRemoved all lore from your &f{item}&a.", "{item}", item);
            return 1;
        }
        if (action.equals("paste")) {
            List<String> copied = CLIPBOARD.get(id);
            if (copied == null || copied.isEmpty()) {
                say(platform, source, "utility.lore-clipboard-empty",
                        "{prefix} &cNothing is copied yet: hold an item with lore and run &f/lore copy&c.");
                return 0;
            }
            if (!platform.setHeldLore(player, copied)) return unsupported(platform, source);
            say(platform, source, "utility.lore-pasted", "{prefix} &aPasted &f{count} &alore line(s) onto your &f{item}&a.",
                    "{count}", Integer.toString(copied.size()), "{item}", item);
            return 1;
        }
        int line = 0;
        if (rawLine != null) {
            int max = lines.size() + (action.equals("insert") ? 1 : 0);
            try {
                line = Integer.parseInt(rawLine);
            } catch (NumberFormatException invalid) {
                line = -1;
            }
            if (line < 1 || line > max) {
                say(platform, source, "utility.lore-no-line", "{prefix} &cThere is no lore line &f{line}&c; the item has &f{count}&c.",
                        "{line}", rawLine, "{count}", Integer.toString(lines.size()));
                return 0;
            }
        }
        if (action.equals("remove")) {
            lines.remove(line - 1);
            if (!platform.setHeldLore(player, lines)) return unsupported(platform, source);
            say(platform, source, "utility.lore-removed", "{prefix} &aRemoved lore line &f{line} &afrom your &f{item}&a.",
                    "{line}", Integer.toString(line), "{item}", item);
            return 1;
        }
        String text = NativePlayerInfo.translateColorCodes(rawText);
        if (visibleLength(text) > MAX_LORE_LENGTH) {
            say(platform, source, "utility.lore-too-long", "{prefix} &cLore lines can be at most &f{max} &ccharacters long.",
                    "{max}", Integer.toString(MAX_LORE_LENGTH));
            return 0;
        }
        if (!action.equals("set") && lines.size() >= MAX_LORE_LINES) {
            say(platform, source, "utility.lore-full", "{prefix} &cItems can have at most &f{max} &clore lines.",
                    "{max}", Integer.toString(MAX_LORE_LINES));
            return 0;
        }
        String key;
        String fallback;
        if (action.equals("add")) {
            lines.add(text);
            line = lines.size();
            key = "utility.lore-added";
            fallback = "{prefix} &aAdded lore line &f{line} &ato your &f{item}&a.";
        } else if (action.equals("set")) {
            lines.set(line - 1, text);
            key = "utility.lore-set";
            fallback = "{prefix} &aReplaced lore line &f{line} &aof your &f{item}&a.";
        } else {
            lines.add(line - 1, text);
            key = "utility.lore-inserted";
            fallback = "{prefix} &aInserted lore line &f{line} &ainto your &f{item}&a.";
        }
        if (!platform.setHeldLore(player, lines)) return unsupported(platform, source);
        say(platform, source, key, fallback, "{line}", Integer.toString(line), "{item}", item);
        return 1;
    }

    // -- helpers ----------------------------------------------------------------------------------

    /** Characters shown, not counting colour codes. */
    static int visibleLength(String text) {
        return strip(text).length();
    }

    private static String strip(String text) {
        return text.replaceAll("§[0-9A-Fa-fK-Ok-oRrXx]", "");
    }

    private static <S, P> int holdItem(NativePlatform<S, P> platform, S source) {
        say(platform, source, "utility.hold-item", "{prefix} &cHold an item in your main hand.");
        return 0;
    }

    private static <S, P> int unsupported(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
        return 0;
    }
}
