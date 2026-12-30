package codes.castled.allium.brigadier;

import codes.castled.allium.chatshare.ChatShare;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeRequestLanding;
import codes.castled.allium.portable.NativeText;
import com.mojang.brigadier.CommandDispatcher;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** A server with no game behind it: sources and players are plain objects, and what is said is recorded. */
final class TestPlatform implements NativePlatform<TestPlatform.Source, TestPlatform.Player> {
    static final class Player {
        final UUID id = UUID.randomUUID();
        final String name;
        boolean op;
        int ping;
        String gameMode = "survival";
        int treeRefreshes;
        Homes.Position position = new Homes.Position("minecraft:overworld", 0.5, 64, 0.5, 0F, 0F);
        String address;
        String kickedFor;
        codes.castled.allium.xp.Experience.State experience = codes.castled.allium.xp.Experience.fromTotal(0);
        int heldCount, heldMax, fireSeconds;
        /** /ice, /rest and /scale: frozen, rested and the base scale (null until set). */
        boolean frozen, rested;
        Double scale;
        /** /bed: the bed or charged anchor the game would respawn the player at (null: none). */
        Homes.Position bed;
        /** Fall protection: in mid-air, and how many slow fall renewals were given. */
        boolean airborne;
        int slowFalls, requestResets;
        int clears;
        /** Items by id in slot order, counted by clearItems; null when this pretend loader cannot count. */
        java.util.LinkedHashMap<String, Integer> items;
        /** The held item: its own name (null for an empty hand), custom name and lore. */
        String heldName, customName, heldId, heldSkullOwner;
        List<String> lore = new ArrayList<>();
        String openMenu;
        /** /allium:enchant: the held item's enchantments by id. */
        final java.util.LinkedHashMap<String, Integer> enchants = new java.util.LinkedHashMap<>();
        /** /firework: the held rocket's explosions (null when no rocket is held), its power and the launches. */
        List<NativeFireworks.Explosion> rocket;
        int rocketPower = 1;
        final List<String> launches = new ArrayList<>();
        /** /unlimited: what each hand holds (a fresh Object stands for a new stack), whether it is plain, and the "used" statistic. */
        String mainItem, offItem;
        int mainCount, offCount;
        Object mainStack = new Object(), offStack = new Object();
        boolean mainPlain = true;
        final java.util.Map<String, Integer> uses = new java.util.HashMap<>();
        final List<NativeText> lines = new ArrayList<>();

        Player(String name, boolean op) {
            this.name = name;
            this.op = op;
            this.address = "10.0.0." + (1 + Math.floorMod(name.hashCode(), 250));
        }

        Source source() {
            return new Source(this, op);
        }

        /** Everything said to the player, colour codes removed. */
        List<String> text() {
            List<String> out = new ArrayList<>();
            for (NativeText line : lines) out.add(line.plain().replaceAll("§.", ""));
            return out;
        }
    }

    /** A command source: a player's, or the console's when {@code player} is null. */
    static final class Source {
        final Player player;
        final boolean gamemaster;

        Source(Player player, boolean gamemaster) {
            this.player = player;
            this.gamemaster = gamemaster;
        }
    }

    final Path folder;
    final NativeConfig config;
    final List<Player> online = new ArrayList<>();
    final List<String> console = new ArrayList<>();
    CommandDispatcher<Source> dispatcher;
    /** Where {@link #teleport} may send players; a teleport into any other world fails. */
    final java.util.Set<String> reachableWorlds = new java.util.LinkedHashSet<>(List.of("minecraft:overworld"));
    Homes.Position spawn;
    final Map<String, int[]> spawnColumns = new java.util.HashMap<>();
    final Map<String, codes.castled.allium.portable.NativeRtp.World> worlds = new java.util.LinkedHashMap<>();
    /** Blocks a player looks at, and which of them may be broken. */
    final Map<Player, int[]> looking = new java.util.HashMap<>();
    final java.util.Set<String> unbreakable = new java.util.HashSet<>();
    final List<String> broken = new ArrayList<>();
    /** Commands run through {@link #runAt}, as "world x y z: command"; entity ids /summon refuses. */
    final List<String> ran = new ArrayList<>();
    final java.util.Set<String> unknownEntities = new java.util.HashSet<>(List.of("minecraft:dragonfly"));
    /** Lightning, explosions and TNT the fun commands made, as "world x y z" (and power or fuse). */
    final List<String> lightnings = new ArrayList<>();
    final List<String> explosions = new ArrayList<>();
    final List<String> tnt = new ArrayList<>();
    /** Players' own time {ticks, relative} and weather, and the world's day time. */
    final Map<Player, long[]> ownTime = new java.util.HashMap<>();
    final Map<Player, Boolean> ownWeather = new java.util.HashMap<>();
    long worldTime = 1000L;
    /** Whether this loader supports names and lore, and the fun commands' world hooks. */
    boolean itemText = true, fun = true;
    boolean companions = true;
    @Override public boolean supportsCompanions() { return companions; }
    /** The server's ban list; null means this loader has none. */
    List<codes.castled.allium.portable.NativeBan> banList = new ArrayList<>();

    TestPlatform(Path folder) {
        this.folder = folder;
        this.config = new NativeConfig(folder);
    }

    Player join(String name, boolean op) {
        Player player = new Player(name, op);
        online.add(player);
        return player;
    }

    Source consoleSource() {
        return new Source(null, true);
    }

    @Override public Path dataDirectory(Source source) { return folder; }
    @Override public NativeConfig config(Source source) { return config; }
    final Predicate<Source> operatorCheck = this::isGamemaster;
    @Override public Predicate<Source> gamemasterRequirement() { return operatorCheck; }
    @Override public boolean isGamemaster(Source source) { return source.gamemaster; }
    @Override public Player playerOrNull(Source source) { return source.player; }
    @Override public UUID id(Player player) { return player.id; }
    @Override public String name(Player player) { return player.name; }
    @Override public Collection<Player> onlinePlayers(Source source) { return new ArrayList<>(online); }
    @Override public Homes.Position positionOf(Player player) { return player.position; }
    NativeRequestLanding.Surface requestSurface = (x, y, z, box) -> y == 63 ? 1 : 0;
    @Override public Homes.Position requestLanding(Player mover, Player anchor) {
        return NativeRequestLanding.find(anchor.position, 0.6, 1.8, -64, 319, 0, 0, 60000000, requestSurface);
    }
    @Override public void resetRequestFall(Player mover) { mover.requestResets++; }
    @Override public Homes.Position defaultSpawn(Source source) { return spawn; }
    @Override public boolean teleport(Source source, Player player, Homes.Position destination) {
        if (destination == null || !reachableWorlds.contains(destination.world)) return false;
        player.position = destination;
        return true;
    }
    @Override public Collection<String> worldIds(Source source) { return new ArrayList<>(worlds.keySet()); }
    @Override public codes.castled.allium.portable.NativeRtp.World world(Source source, String id) { return worlds.get(id); }
    @Override public int[] worldSpawnColumn(Source source, String id) {
        return spawnColumns.containsKey(id) ? spawnColumns.get(id) : NativePlatform.super.worldSpawnColumn(source, id);
    }
    @Override public void reply(Source source, String message) { console.add(message); }
    @Override public void send(Player player, String message) { player.lines.add(NativeText.of(message)); }
    @Override public void send(Player player, NativeText line) { player.lines.add(line); }
    final List<String> captures = new ArrayList<>();
    final Map<String, List<ChatShare.Item>> shareItems = new java.util.HashMap<>();
    @Override public ChatShare chatShare(Player player, String type) {
        captures.add(type);
        return new ChatShare(player.name, type, shareItems.getOrDefault(type, List.of()));
    }
    final List<String> broadcasts = new ArrayList<>();
    @Override public void broadcast(Source source, String message) { broadcasts.add(message.replaceAll("§.", "")); }
    @Override public void heal(Player player) { }
    /** Whether this loader has the scale attribute (1.20.5+). */
    boolean scaleAttribute = true;
    @Override public boolean airborne(Player player) { return player.airborne; }
    @Override public boolean giveSlowFall(Player player, int seconds) { player.slowFalls++; return true; }
    /** Whether this loader can read respawn points. */
    boolean respawns = true;
    @Override public boolean respawnPointsSupported() { return respawns; }
    @Override public Homes.Position respawnPoint(Player player) { return respawns ? player.bed : null; }
    @Override public boolean freeze(Player player) { player.frozen = true; return true; }
    @Override public boolean resetRest(Player player) { player.rested = true; return true; }
    @Override public boolean setScale(Player player, double scale) {
        if (!scaleAttribute) return false;
        player.scale = scale;
        return true;
    }
    @Override public boolean ignite(Player player, int seconds) { player.fireSeconds = seconds; return true; }
    @Override public void feed(Player player) { }
    @Override public boolean toggleFly(Player player) { return false; }
    @Override public String gameMode(Player player) { return player.gameMode; }
    @Override public boolean setGameMode(Player player, String mode) { player.gameMode = mode; return true; }
    @Override public int seaLevel(Player player) { return 63; }
    @Override public int ping(Player player) { return player.ping; }
    @Override public boolean setTime(Source source, long ticks) { return false; }
    @Override public boolean setWeather(Source source, String mode) { return false; }
    @Override public void clearInventory(Player player) { player.clears++; }
    @Override public Boolean placeableBlock(String itemId) {
        return Arrays.asList("minecraft:stone", "minecraft:dirt", "minecraft:oak_planks").contains(itemId);
    }

    @Override public NativeUnlimited.Snapshot unlimitedSnapshot(Player player, java.util.Set<String> items) {
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        for (String item : items) counts.put(item, player.uses.getOrDefault(item, 0));
        return new NativeUnlimited.Snapshot(new NativeUnlimited.Hand(player.mainStack, player.mainCount > 0 ? player.mainItem : null, player.mainCount, player.mainPlain),
                new NativeUnlimited.Hand(player.offStack, player.offCount > 0 ? player.offItem : null, player.offCount, true), counts);
    }

    @Override public boolean setHeld(Player player, boolean offhand, String item, int count) {
        if (offhand) {
            player.offItem = item;
            player.offCount = count;
            player.offStack = new Object();
        } else {
            player.mainItem = item;
            player.mainCount = count;
            player.mainStack = new Object();
        }
        return true;
    }

    /** False makes /firework unsupported. */
    boolean fireworks = true;

    @Override public Integer heldFireworkEffects(Player player) {
        if (!fireworks) return null;
        return player.rocket == null ? -1 : player.rocket.size();
    }

    @Override public boolean editHeldFirework(Player player, boolean clear, Integer power, List<NativeFireworks.Explosion> add) {
        if (!fireworks || player.rocket == null) return false;
        if (clear) player.rocket.clear();
        if (power != null) player.rocketPower = power;
        player.rocket.addAll(add);
        return true;
    }

    @Override public boolean launchHeldFirework(Player player, int count, boolean aimed) {
        if (!fireworks || player.rocket == null) return false;
        player.launches.add(count + (aimed ? " aimed" : ""));
        return true;
    }

    /** A pretend enchantment table: ids with their maximum level; empty when this loader cannot enchant. */
    final java.util.LinkedHashMap<String, Integer> enchantMax = new java.util.LinkedHashMap<>();
    {
        enchantMax.put("minecraft:sharpness", 5);
        enchantMax.put("minecraft:smite", 5);
        enchantMax.put("minecraft:unbreaking", 3);
        enchantMax.put("minecraft:sweeping_edge", 3);
        enchantMax.put("minecraft:aqua_affinity", 1);
    }

    @Override public List<String> enchantmentIds(Source source) { return new ArrayList<>(enchantMax.keySet()); }

    /** Sharpness and smite clash, aqua affinity only goes on helmets, books take anything. */
    @Override public NativeEnchanting.Outcome enchantHeld(Player player, String id, int level, boolean unsafe) {
        if (enchantMax.isEmpty()) return null;
        String item = player.heldName == null ? "" : player.heldName;
        if (player.heldName == null) return NativeEnchanting.Outcome.of(NativeEnchanting.Outcome.Kind.NO_ITEM, id, item);
        if (level == 0) {
            player.enchants.remove(id);
            return NativeEnchanting.Outcome.of(NativeEnchanting.Outcome.Kind.REMOVED, NativeEnchanting.title(id), item);
        }
        boolean capped = false;
        if (!unsafe) {
            boolean book = "minecraft:enchanted_book".equals(player.heldId);
            if (!book && id.equals("minecraft:aqua_affinity") && (player.heldId == null || !player.heldId.endsWith("_helmet"))) {
                return NativeEnchanting.Outcome.of(NativeEnchanting.Outcome.Kind.NOT_APPLICABLE, NativeEnchanting.title(id), item);
            }
            for (String other : player.enchants.keySet()) {
                boolean clash = (id.equals("minecraft:sharpness") && other.equals("minecraft:smite"))
                        || (id.equals("minecraft:smite") && other.equals("minecraft:sharpness"));
                if (clash) return new NativeEnchanting.Outcome(NativeEnchanting.Outcome.Kind.CONFLICT, 0, false,
                        NativeEnchanting.title(id), item, NativeEnchanting.title(other));
            }
            if (level > enchantMax.get(id)) {
                level = enchantMax.get(id);
                capped = true;
            }
        }
        player.enchants.put(id, level);
        return new NativeEnchanting.Outcome(NativeEnchanting.Outcome.Kind.APPLIED, level, capped, NativeEnchanting.title(id), item, null);
    }

    @Override public Integer clearItems(Player player, java.util.function.BiPredicate<Integer, String> matches, int max) {
        if (player.items == null) return null;
        player.clears++;
        int remaining = max;
        int slot = 0;
        for (java.util.Map.Entry<String, Integer> entry : player.items.entrySet()) {
            if (remaining == 0 || !matches.test(slot++, entry.getKey())) continue;
            int taken = Math.min(remaining, entry.getValue());
            entry.setValue(entry.getValue() - taken);
            remaining -= taken;
        }
        player.items.values().removeIf(count -> count == 0);
        return max - remaining;
    }
    @Override public String heldItemId(Player player) { return player.heldId; }
    @Override public Boolean heldSkullHasOwner(Player player) { return player.heldSkullOwner != null; }
    @Override public boolean setHeldSkullOwner(Player player, String owner) { player.heldSkullOwner = owner; return true; }
    @Override public int heldItemCount(Player player) { return player.heldCount; }
    @Override public int consumeHeldItem(Player player) {
        int removed = player.heldCount;
        player.heldCount = 0;
        player.heldId = player.heldName = player.customName = null;
        return removed;
    }
    @Override public Map<String, Integer> consumeSellableItems(Player player, Predicate<String> sellable) { return Collections.emptyMap(); }
    @Override public Object serverHandle(Source source) { return null; }
    @Override public int maxPlayers(Source source) { return 20; }
    @Override public String serverName(Source source) { return "Test"; }
    @Override public void kick(Player player, String reason) { player.kickedFor = reason; online.remove(player); }
    @Override public boolean supportsBans() { return banList != null; }
    /** Whether this loader refuses joining players for /lockdown and /maintenance. */
    boolean loginGate = true;
    @Override public boolean supportsLoginGate() { return loginGate; }
    /** Action bars sent to each player, colour codes removed. */
    final Map<Player, List<String>> actionBars = new java.util.HashMap<>();
    boolean timedActionBar = true;
    @Override public boolean supportsTimedActionBar() { return timedActionBar; }
    @Override public void sendActionBar(Player player, String message) {
        actionBars.computeIfAbsent(player, ignored -> new ArrayList<>()).add(message.replaceAll("§.", ""));
    }
    /** When set, {@code %player:name%} fills with the viewer's name, as Text Placeholder API would. */
    String placeholders;
    Collection<String> placeholderIds = List.of();
    int placeholderExpansions;
    @Override public String placeholderProvider() { return placeholders; }
    @Override public Collection<String> placeholderIds() { return placeholderIds; }
    @Override public String expandPlaceholders(Source source, String template) {
        placeholderExpansions++;
        if (placeholders == null || template == null || source == null || source.player == null) return template;
        return template.replace("%player:name%", source.player.name);
    }
    @Override public boolean ban(Source source, UUID id, String name, long expires, String reason, String actor) {
        banList.add(new codes.castled.allium.portable.NativeBan(name, false, reason, actor, expires));
        return true;
    }
    @Override public int pardon(Source source, String name) {
        int before = banList.size();
        banList.removeIf(b -> !b.ip && b.target.equalsIgnoreCase(name));
        return before - banList.size();
    }
    @Override public boolean banIp(Source source, String address, long expires, String reason, String actor) {
        banList.add(new codes.castled.allium.portable.NativeBan(address, true, reason, actor, expires));
        return true;
    }
    @Override public int pardonIp(Source source, String address) {
        int before = banList.size();
        banList.removeIf(b -> b.ip && b.target.equals(address));
        return before - banList.size();
    }
    @Override public List<codes.castled.allium.portable.NativeBan> bans(Source source) { return new ArrayList<>(banList); }
    @Override public String addressOf(Player player) { return player.address; }
    @Override public codes.castled.allium.xp.Experience.State experience(Player player) { return player.experience; }
    @Override public boolean setExperience(Player player, codes.castled.allium.xp.Experience.State state) { player.experience = state; return true; }
    @Override public int[] heldStack(Player player) { return new int[]{player.heldCount, player.heldMax}; }
    @Override public boolean setHeldCount(Player player, int count) {
        if (player.heldCount == 0 || count > player.heldMax) return false;
        player.heldCount = count;
        return true;
    }
    @Override public int[] targetBlock(Player player, int range) { return looking.get(player); }
    @Override public Boolean breakBlock(Player player, int x, int y, int z) {
        String key = x + "," + y + "," + z;
        if (unbreakable.contains(key)) return false;
        broken.add(key);
        return true;
    }
    @Override public Integer runAt(Source source, String worldId, double x, double y, double z, String command) {
        String[] words = command.split(" ");
        if (words[0].equals("summon") && unknownEntities.contains(words[1])) throw new IllegalArgumentException("Unknown entity");
        ran.add(worldId + " " + x + " " + y + " " + z + ": " + command);
        return 1;
    }
    @Override public double[] targetFace(Player player, int range) {
        int[] block = looking.get(player);
        return block == null ? null : new double[]{block[0] + 0.5, block[1] + 1.5, block[2] + 0.5};
    }
    @Override public Integer surfaceY(Source source, String worldId, int x, int z) { return fun ? 70 : null; }
    @Override public boolean lightning(Source source, String worldId, double x, double y, double z) {
        if (fun) lightnings.add(worldId + " " + x + " " + y + " " + z);
        return fun;
    }
    @Override public boolean explode(Source source, String worldId, double x, double y, double z, float power) {
        if (fun) explosions.add(worldId + " " + x + " " + y + " " + z + " " + power);
        return fun;
    }
    @Override public boolean primeTnt(Source source, String worldId, double x, double y, double z, int fuse, Player owner) {
        if (fun) tnt.add(worldId + " " + x + " " + y + " " + z + " " + fuse);
        return fun;
    }
    @Override public Long worldDayTime(Player player) { return fun ? worldTime : null; }
    @Override public long[] playerTime(Player player) { return ownTime.get(player); }
    @Override public boolean setPlayerTime(Player player, Long ticks, boolean relative) {
        if (!fun) return false;
        if (ticks == null) ownTime.remove(player);
        else ownTime.put(player, new long[]{ticks, relative ? 1L : 0L});
        return true;
    }
    @Override public Boolean playerWeather(Player player) { return ownWeather.get(player); }
    @Override public boolean setPlayerWeather(Player player, Boolean storm) {
        if (!fun) return false;
        if (storm == null) ownWeather.remove(player);
        else ownWeather.put(player, storm);
        return true;
    }
    /** Which /give lines this pretend game version parses, the free storage slots, and what /createkit captures. */
    java.util.function.Predicate<String> parses = command -> true;
    int free = 36;
    List<String> storage = new ArrayList<>();
    @Override public Boolean canRun(Source source, String command) { return parses.test(command); }
    final Map<String, Integer> stackSizes = new java.util.HashMap<>();
    final List<String> emptyArmor = new ArrayList<>();
    @Override public Collection<String> itemIds() { return stackSizes.keySet(); }
    @Override public Collection<String> emptyArmorSlots(Player player) { return emptyArmor; }
    @Override public Integer maxStackSize(Source source, String itemId) {
        if (!stackSizes.isEmpty()) return stackSizes.get(itemId);
        return itemId.endsWith("_sword") || itemId.endsWith("_pickaxe") ? 1 : 64;
    }
    @Override public Integer freeSlots(Player player) { return free; }
    /** What /condense makes (null for unsupported) and the item it was limited to. */
    Integer condensed = 0;
    String condenseOnly = "unset";
    @Override public Integer condense(Player player, String onlyItem) { condenseOnly = onlyItem; return condensed; }
    @Override public List<String> storageItemSpecs(Player player) { return new ArrayList<>(storage); }
    final Map<Player, String> glows = new java.util.HashMap<>();
    final java.util.Set<Player> spectatorGlow = new java.util.HashSet<>();
    @Override public boolean setGlow(Player player, String choice) {
        if (!fun) return false;
        if (choice == null) glows.remove(player); else glows.put(player, choice);
        return true;
    }
    @Override public Boolean toggleGlowSpectatorOnly(Player player) {
        if (!fun) return null;
        if (!spectatorGlow.add(player)) spectatorGlow.remove(player);
        return spectatorGlow.contains(player);
    }
    /** What /sudo made each player do, as "Name: /command" or "Name: message". */
    final List<String> sudoed = new ArrayList<>();
    @Override public boolean runAs(Player player, String command) {
        if (!fun) return false;
        sudoed.add(player.name + ": /" + command);
        return true;
    }
    @Override public boolean chatAs(Player player, String message) {
        if (!fun) return false;
        sudoed.add(player.name + ": " + message);
        return true;
    }
    @Override public String heldItemName(Player player) {
        return player.heldName == null ? null : player.customName != null ? player.customName.replaceAll("§.", "") : player.heldName;
    }
    @Override public String heldCustomName(Player player) { return itemText && player.heldName != null ? player.customName : null; }
    @Override public boolean setHeldCustomName(Player player, String name) {
        if (!itemText || player.heldName == null) return false;
        player.customName = name;
        return true;
    }
    @Override public List<String> heldLore(Player player) {
        return itemText && player.heldName != null ? new ArrayList<>(player.lore) : null;
    }
    @Override public boolean setHeldLore(Player player, List<String> lines) {
        if (!itemText || player.heldName == null) return false;
        player.lore = new ArrayList<>(lines);
        return true;
    }
    @Override public boolean openMenu(Player viewer, String kind, Player owner) { viewer.openMenu = kind + ":" + owner.name; return true; }
    @Override public boolean isGamemasterPlayer(Player player) { return player.op; }
    @Override public String versionLine(Source source) { return "Allium test"; }
    @Override public CommandDispatcher<Source> commandDispatcher(Source source) { return dispatcher; }
    @Override public void refreshCommands(Player player) { player.treeRefreshes++; }
    @Override public Source sourceOf(Player player) { return player.source(); }
}
