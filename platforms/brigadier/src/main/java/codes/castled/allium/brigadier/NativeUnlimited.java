package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativePermissions;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /unlimited <list|item|clear> [player]} ({@code /ul}, {@code /unl}), as on Paper: a block
 * placed in survival from a hand holding a plain stack of one of the player's unlimited items is put
 * back. Native servers have no block-place event, so each tick compares the game's "used" statistic
 * for those items, which placing raises and dropping does not, and refills the hand that held them
 * when it holds exactly what is left after the placements. Lists live in {@code unlimited.properties}.
 */
public final class NativeUnlimited {
    static final String BASE = "allium.unlimited", OTHERS = "allium.unlimited.others";
    static final String USAGE = "/unlimited <list|item|clear> [player]";
    private static final String FILE = "unlimited.properties";

    /** One hand: an opaque handle for the stack (the same while the slot is unchanged), its item and count. */
    public static final class Hand {
        public final Object stack;
        public final String item;
        public final int count;
        public final boolean plain;

        public Hand(Object stack, String item, int count, boolean plain) {
            this.stack = stack;
            this.item = item;
            this.count = count;
            this.plain = plain;
        }

        boolean empty() {
            return item == null || count <= 0;
        }
    }

    /** Both hands and the "used" statistic for each unlimited item, read in one tick. */
    public static final class Snapshot {
        public final Hand main, off;
        public final Map<String, Integer> uses;

        public Snapshot(Hand main, Hand off, Map<String, Integer> uses) {
            this.main = main;
            this.off = off;
            this.uses = uses;
        }
    }

    private static final Map<Path, Map<UUID, TreeSet<String>>> LISTS = new ConcurrentHashMap<Path, Map<UUID, TreeSet<String>>>();
    private static final Map<UUID, Snapshot> SEEN = new HashMap<UUID, Snapshot>();

    private NativeUnlimited() {}

    static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform) {
        LiteralArgumentBuilder<S> root = LiteralArgumentBuilder.<S>literal("allium:unlimited")
                .requires(platform.operatorPermission(BASE))
                .executes(ctx -> usage(platform, ctx.getSource()))
                .then(RequiredArgumentBuilder.<S, String>argument("arguments", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
                            int space = typed.lastIndexOf(' ');
                            String word = typed.substring(space + 1);
                            SuggestionsBuilder at = builder.createOffset(builder.getStart() + space + 1);
                            if (space < 0) {
                                for (String option : new String[]{"list", "clear"}) if (option.startsWith(word)) at.suggest(option);
                                int offered = 0;
                                for (String id : platform.itemIds()) {
                                    String name = shortName(id);
                                    if (offered < 64 && name.startsWith(word) && Boolean.TRUE.equals(platform.placeableBlock(id))
                                            && mayToggle(platform, ctx.getSource(), name)) {
                                        at.suggest(name);
                                        offered++;
                                    }
                                }
                            } else if (NativeHelpCommands.permitted(platform, ctx.getSource(), OTHERS)) {
                                for (P player : platform.onlinePlayers(ctx.getSource())) {
                                    if (platform.name(player).toLowerCase(Locale.ROOT).startsWith(word)) at.suggest(platform.name(player));
                                }
                            }
                            return at.buildFuture();
                        })
                        .executes(ctx -> run(platform, ctx.getSource(), StringArgumentType.getString(ctx, "arguments"))));
        NativeCommandTree.register(dispatcher, root, "unlimited", "ul", "unl");
    }

    static <S, P> int run(NativePlatform<S, P> platform, S source, String arguments) {
        String[] args = arguments.trim().split("\\s+");
        if (args.length == 0 || args[0].isEmpty() || args.length > 2) return usage(platform, source);
        P target;
        if (args.length == 2) {
            if (!NativeHelpCommands.permitted(platform, source, OTHERS)) {
                say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to do that.");
                return 0;
            }
            target = NativeCommands.resolvePlayer(platform, source, args[1]);
        } else {
            target = platform.playerOrNull(source);
            if (target == null) return usage(platform, source);
        }
        if (target == null) return 0;
        Path data = platform.dataDirectory(source);
        UUID id = platform.id(target);
        String name = platform.name(target);
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("list")) {
            TreeSet<String> items = items(data, id);
            say(platform, source, "utility.unlimited-list", "{prefix} &7Unlimited blocks for &f{player}&7: &f{items}",
                    "{player}", name, "{items}", items.isEmpty() ? "-" : String.join(", ", items));
            return 1;
        }
        if (sub.equals("clear")) {
            save(data, id, new TreeSet<String>());
            say(platform, source, "utility.unlimited-cleared", "{prefix} &aCleared unlimited blocks for &f{player}&a.", "{player}", name);
            return 1;
        }
        String itemId = sub.contains(":") ? sub : "minecraft:" + sub;
        Boolean placeable = platform.placeableBlock(itemId);
        if (placeable == null) {
            say(platform, source, "error.unsupported-version", "{prefix} &cThis feature is not supported on this server version.");
            return 0;
        }
        if (!placeable) {
            say(platform, source, "utility.unlimited-invalid", "{prefix} &cChoose a placeable block item.");
            return 0;
        }
        String item = shortName(itemId);
        TreeSet<String> items = items(data, id);
        boolean enabled = !items.remove(item);
        if (enabled) {
            if (!mayToggle(platform, source, item)) {
                say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to do that.");
                return 0;
            }
            items.add(item);
        }
        save(data, id, items);
        if (enabled) {
            say(platform, source, "utility.unlimited-on", "{prefix} &aEnabled unlimited &f{item} &afor &f{player}&a.", "{player}", name, "{item}", item);
        } else {
            say(platform, source, "utility.unlimited-off", "{prefix} &aDisabled unlimited &f{item} &afor &f{player}&a.", "{player}", name, "{item}", item);
        }
        return 1;
    }

    /**
     * Puts back blocks placed since the last tick. Only players in survival with {@code allium.unlimited}
     * and a non-empty list are read; anyone else's last reading is forgotten.
     */
    public static <S, P> void tick(NativePlatform<S, P> platform, S console) {
        Map<UUID, TreeSet<String>> lists = LISTS.get(key(platform.dataDirectory(console)));
        if (lists == null || lists.isEmpty()) {
            SEEN.clear();
            return;
        }
        Map<UUID, Snapshot> next = new HashMap<UUID, Snapshot>();
        for (P player : platform.onlinePlayers(console)) {
            UUID id = platform.id(player);
            TreeSet<String> items = lists.get(id);
            if (items == null || items.isEmpty() || !"survival".equals(platform.gameMode(player))
                    || !NativePermissions.has(id, BASE, platform.isGamemasterPlayer(player))) continue;
            Snapshot now = platform.unlimitedSnapshot(player, items);
            if (now == null) continue;
            Snapshot before = SEEN.get(id);
            if (before != null) now = refill(platform, player, items, before, now);
            next.put(id, now);
        }
        SEEN.clear();
        SEEN.putAll(next);
    }

    private static <S, P> Snapshot refill(NativePlatform<S, P> platform, P player, TreeSet<String> items, Snapshot before, Snapshot now) {
        for (String item : items) {
            Integer then = before.uses.get(item), later = now.uses.get(item);
            if (then == null || later == null || later <= then) continue;
            int placed = later - then;
            for (boolean off : new boolean[]{false, true}) {
                Hand was = off ? before.off : before.main, is = off ? now.off : now.main;
                if (was.empty() || !item.equals(was.item) || !was.plain || placed > was.count) continue;
                int left = was.count - placed;
                boolean expected = left == 0 ? is.empty() || is.stack == was.stack
                        : is.stack == was.stack && item.equals(is.item) && is.plain && is.count == left;
                if (!expected || !platform.setHeld(player, off, item, was.count)) continue;
                Snapshot refreshed = platform.unlimitedSnapshot(player, items);
                return refreshed == null ? now : refreshed;
            }
        }
        return now;
    }

    /** The player's unlimited items, short names ({@code stone}, {@code mod:block}). */
    static TreeSet<String> items(Path data, UUID player) {
        TreeSet<String> items = lists(data).get(player);
        return items == null ? new TreeSet<String>() : new TreeSet<String>(items);
    }

    private static Map<UUID, TreeSet<String>> lists(Path data) {
        return LISTS.computeIfAbsent(key(data), NativeUnlimited::load);
    }

    private static Map<UUID, TreeSet<String>> load(Path data) {
        Map<UUID, TreeSet<String>> out = new ConcurrentHashMap<UUID, TreeSet<String>>();
        Path file = data.resolve(FILE);
        if (!Files.isRegularFile(file)) return out;
        Properties stored = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            stored.load(in);
        } catch (IOException unreadable) {
            return out;
        }
        for (String key : stored.stringPropertyNames()) {
            try {
                TreeSet<String> items = new TreeSet<String>();
                for (String item : stored.getProperty(key).split(",")) if (!item.trim().isEmpty()) items.add(item.trim());
                if (!items.isEmpty()) out.put(UUID.fromString(key), items);
            } catch (IllegalArgumentException notAPlayer) {
                // skip
            }
        }
        return out;
    }

    private static synchronized void save(Path data, UUID player, TreeSet<String> items) {
        Map<UUID, TreeSet<String>> lists = lists(data);
        if (items.isEmpty()) lists.remove(player);
        else lists.put(player, new TreeSet<String>(items));
        Properties stored = new Properties();
        for (Map.Entry<UUID, TreeSet<String>> entry : lists.entrySet()) stored.setProperty(entry.getKey().toString(), String.join(",", entry.getValue()));
        try {
            Files.createDirectories(data);
            Path tmp = data.resolve(FILE + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp)) {
                stored.store(out, "Allium unlimited blocks: player=item,item");
            }
            Files.move(tmp, data.resolve(FILE), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException unwritable) {
            // the list still applies until the server stops
        }
    }

    private static Path key(Path data) {
        return data.toAbsolutePath().normalize();
    }

    /** As on Paper: {@code allium.unlimited.item.<item>} when set, else {@code allium.unlimited.item.*}. */
    static <S, P> boolean mayToggle(NativePlatform<S, P> platform, S source, String item) {
        P player = platform.playerOrNull(source);
        if (player == null) return true;
        Boolean set = NativePermissions.check(platform.id(player), "allium.unlimited.item." + item);
        if (set != null) return set;
        return NativeHelpCommands.permitted(platform, source, "allium.unlimited.item.*");
    }

    public static String shortName(String id) {
        return id.startsWith("minecraft:") ? id.substring(10) : id;
    }

    /** Forgets every list and reading; for tests. */
    static void reset() {
        LISTS.clear();
        SEEN.clear();
    }

    static Map<UUID, Snapshot> seen() {
        return Collections.unmodifiableMap(SEEN);
    }

    private static <S, P> int usage(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.invalid-args", "{prefix} &cUsage: {usage}", "{usage}", USAGE);
        return 0;
    }
}
