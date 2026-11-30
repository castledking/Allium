package codes.castled.allium.legacy;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

/**
 * Inventory snapshots and {@code /restore [player]} on 1.12.2–1.19.4, with the same {@code restore}
 * settings as Allium-Paper: {@code snapshot-on}, {@code autosave-minutes}, {@code retention-days}
 * and {@code max-snapshots-per-player}. A snapshot holds the 36 storage slots, armour, off-hand,
 * selected hotbar slot, experience, ender chest and where it was taken, one YAML file per snapshot
 * under {@code restore/<uuid>/}. The history GUI pages them newest first; a snapshot opens a
 * read-only panel whose buttons restore everything, the inventory, the armour and off-hand, the
 * experience or the ender chest to its owner, or teleport to where it was taken. An offline owner's
 * restore waits in {@code restore/pending/} and is applied on their next join.
 */
final class LegacyRestore implements Listener {
    static final String PERMISSION = "allium.restore";
    static final String PERMISSION_OTHERS = "allium.restore.others";
    static final int PAGE_SIZE = 45;

    /** What a snapshot was taken for, in the words its file name and icon use. */
    enum Reason { DEATH, LOGIN, LOGOUT, WORLD_CHANGE, GAMEMODE_CHANGE, AUTOSAVE }

    /** The parts a restore replaces. */
    enum Part {
        ALL("inventory, armor, offhand, experience and ender chest"),
        INVENTORY("inventory"),
        ARMOR("armor and offhand"),
        XP("experience"),
        ENDER("ender chest");

        final String label;

        Part(String label) {
            this.label = label;
        }
    }

    /** Turns items into YAML and back; Bukkit's own serialization outside tests. */
    interface ItemCodec {
        void write(ConfigurationSection section, String key, ItemStack item);

        ItemStack read(ConfigurationSection section, String key);

        ItemCodec BUKKIT = new ItemCodec() {
            @Override
            public void write(ConfigurationSection section, String key, ItemStack item) {
                section.set(key, item);
            }

            @Override
            public ItemStack read(ConfigurationSection section, String key) {
                return section.getItemStack(key);
            }
        };
    }

    static final class Snapshot {
        final String id;
        final UUID player;
        final String name;
        final String reason;
        final long createdAt;
        final String world;
        final double x, y, z;
        final float yaw, pitch;
        final int level;
        final float exp;
        final int total;
        final int heldSlot;
        final ItemStack[] storage;
        final ItemStack[] armor;
        final ItemStack offhand;
        final ItemStack[] ender;

        Snapshot(String id, UUID player, String name, String reason, long createdAt, String world, double x, double y,
                 double z, float yaw, float pitch, int level, float exp, int total, int heldSlot, ItemStack[] storage,
                 ItemStack[] armor, ItemStack offhand, ItemStack[] ender) {
            this.id = id;
            this.player = player;
            this.name = name;
            this.reason = reason;
            this.createdAt = createdAt;
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.level = level;
            this.exp = exp;
            this.total = total;
            this.heldSlot = heldSlot;
            this.storage = storage;
            this.armor = armor;
            this.offhand = offhand;
            this.ender = ender;
        }
    }

    private final JavaPlugin plugin;
    private final LegacyMessageManager messages;
    private final Supplier<FileConfiguration> config;
    private final BiFunction<CommandSender, String, Player> findPlayer;
    private final BiPredicate<CommandSender, Player> canSee;
    private final File root;
    ItemCodec codec = ItemCodec.BUKKIT;
    /** One writer, so a player's snapshots are saved and pruned in the order they were taken. */
    private ExecutorService writer;
    private BukkitTask autosave;
    private Set<Reason> triggers = EnumSet.allOf(Reason.class);
    private long retentionMillis = 14L * 86_400_000L;
    private int maxPerPlayer = 50;
    /** Snapshot times never repeat, so two in one millisecond keep separate files. */
    private long lastId;

    LegacyRestore(JavaPlugin plugin, LegacyMessageManager messages, Supplier<FileConfiguration> config,
                  BiFunction<CommandSender, String, Player> findPlayer, BiPredicate<CommandSender, Player> canSee) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.findPlayer = findPlayer;
        this.canSee = canSee;
        this.root = new File(plugin.getDataFolder(), "restore");
    }

    // -- Lifecycle --------------------------------------------------------------------------------

    void enable() {
        reload();
        if (writer == null || writer.isShutdown()) {
            writer = Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "Allium restore writer");
                thread.setDaemon(true);
                return thread;
            });
        }
    }

    void reload() {
        FileConfiguration cfg = config.get();
        List<String> wanted = cfg == null ? null : cfg.getStringList("restore.snapshot-on");
        Set<Reason> chosen = EnumSet.noneOf(Reason.class);
        if (wanted == null || cfg.get("restore.snapshot-on") == null) chosen = EnumSet.allOf(Reason.class);
        else for (String raw : wanted) {
            try {
                chosen.add(Reason.valueOf(raw.trim().toUpperCase(Locale.ROOT).replace('-', '_')));
            } catch (IllegalArgumentException unknown) {
                plugin.getLogger().warning("restore.snapshot-on: unknown trigger '" + raw + "'");
            }
        }
        if (cfg != null && !cfg.getBoolean("modules.restore", true)) chosen = EnumSet.noneOf(Reason.class);
        triggers = chosen;
        retentionMillis = Math.max(0L, cfg == null ? 14L : cfg.getLong("restore.retention-days", 14L)) * 86_400_000L;
        maxPerPlayer = Math.max(1, cfg == null ? 50 : cfg.getInt("restore.max-snapshots-per-player", 50));
        long minutes = Math.max(0L, cfg == null ? 10L : cfg.getLong("restore.autosave-minutes", 10L));
        if (autosave != null) autosave.cancel();
        autosave = null;
        if (minutes > 0 && triggers.contains(Reason.AUTOSAVE)) {
            long ticks = minutes * 60L * 20L;
            try {
                autosave = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
                    for (Player player : plugin.getServer().getOnlinePlayers()) snapshot(player, Reason.AUTOSAVE);
                }, ticks, ticks);
            } catch (RuntimeException unavailable) {
                autosave = null;
            }
        }
    }

    /** Takes the logout snapshots the shutdown would otherwise miss, then waits for every write. */
    void disable() {
        if (autosave != null) autosave.cancel();
        autosave = null;
        if (triggers.contains(Reason.LOGOUT)) {
            for (Player player : plugin.getServer().getOnlinePlayers()) snapshot(player, Reason.LOGOUT);
        }
        if (writer != null) {
            writer.shutdown();
            try {
                if (!writer.awaitTermination(10, TimeUnit.SECONDS)) {
                    plugin.getLogger().warning("Restore snapshots were still being saved at shutdown.");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // -- Snapshots --------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDeath(PlayerDeathEvent event) {
        if (triggers.contains(Reason.DEATH)) snapshot(event.getEntity(), Reason.DEATH);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        applyPending(player);
        if (triggers.contains(Reason.LOGIN)) snapshot(player, Reason.LOGIN);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        if (triggers.contains(Reason.LOGOUT)) snapshot(event.getPlayer(), Reason.LOGOUT);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        if (triggers.contains(Reason.WORLD_CHANGE)) snapshot(event.getPlayer(), Reason.WORLD_CHANGE);
    }

    /** Before the creative manager (HIGHEST) swaps inventories, so the snapshot holds the old one. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        if (triggers.contains(Reason.GAMEMODE_CHANGE)) snapshot(event.getPlayer(), Reason.GAMEMODE_CHANGE);
    }

    /** Captures the player now (on the main thread) and saves the snapshot on the writer. */
    void snapshot(Player player, Reason reason) {
        if (player == null) return;
        final Snapshot snapshot;
        try {
            snapshot = capture(player, reason.name());
        } catch (RuntimeException failure) {
            plugin.getLogger().warning("Could not capture a " + reason + " snapshot of " + player.getName() + ": " + failure);
            return;
        }
        Runnable save = () -> {
            try {
                save(snapshot);
                prune(snapshot.player, System.currentTimeMillis());
            } catch (IOException | RuntimeException failure) {
                plugin.getLogger().warning("Could not save a " + reason + " snapshot of " + snapshot.name + ": " + failure);
            }
        };
        if (writer == null || writer.isShutdown()) save.run();
        else writer.execute(save);
    }

    synchronized String nextId() {
        long now = Math.max(System.currentTimeMillis(), lastId + 1);
        lastId = now;
        return String.format(Locale.ROOT, "%013d", now);
    }

    Snapshot capture(Player player, String reason) {
        PlayerInventory inventory = player.getInventory();
        Location at = player.getLocation();
        ItemStack[] storage = new ItemStack[36];
        for (int slot = 0; slot < 36; slot++) storage[slot] = copy(inventory.getItem(slot));
        ItemStack[] armor = copyAll(inventory.getArmorContents(), 4);
        ItemStack[] ender = copyAll(player.getEnderChest().getContents(), 27);
        String id = nextId() + "-" + reason;
        return new Snapshot(id, player.getUniqueId(), player.getName(), reason, Long.parseLong(id.substring(0, 13)),
                at.getWorld() == null ? "" : at.getWorld().getName(), at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch(),
                player.getLevel(), player.getExp(), player.getTotalExperience(), inventory.getHeldItemSlot(),
                storage, armor, copy(inventory.getItemInOffHand()), ender);
    }

    private static ItemStack copy(ItemStack item) {
        return item == null || item.getType() == Material.AIR ? null : item.clone();
    }

    private static ItemStack[] copyAll(ItemStack[] items, int size) {
        ItemStack[] out = new ItemStack[size];
        for (int i = 0; items != null && i < Math.min(size, items.length); i++) out[i] = copy(items[i]);
        return out;
    }

    File folder(UUID player) {
        return new File(root, player.toString());
    }

    void save(Snapshot snapshot) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("name", snapshot.name);
        yaml.set("reason", snapshot.reason);
        yaml.set("created", snapshot.createdAt);
        yaml.set("world", snapshot.world);
        yaml.set("x", snapshot.x);
        yaml.set("y", snapshot.y);
        yaml.set("z", snapshot.z);
        yaml.set("yaw", (double) snapshot.yaw);
        yaml.set("pitch", (double) snapshot.pitch);
        yaml.set("level", snapshot.level);
        yaml.set("exp", (double) snapshot.exp);
        yaml.set("total", snapshot.total);
        yaml.set("held", snapshot.heldSlot);
        writeItems(yaml.createSection("storage"), snapshot.storage);
        writeItems(yaml.createSection("armor"), snapshot.armor);
        if (snapshot.offhand != null) codec.write(yaml, "offhand", snapshot.offhand);
        writeItems(yaml.createSection("ender"), snapshot.ender);
        File folder = folder(snapshot.player);
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("cannot create " + folder);
        File target = new File(folder, snapshot.id + ".yml");
        File temp = new File(folder, snapshot.id + ".yml.tmp");
        yaml.save(temp);
        if (!temp.renameTo(target)) {
            if (!target.delete() || !temp.renameTo(target)) throw new IOException("cannot write " + target);
        }
    }

    private void writeItems(ConfigurationSection section, ItemStack[] items) {
        for (int i = 0; i < items.length; i++) if (items[i] != null) codec.write(section, Integer.toString(i), items[i]);
    }

    private ItemStack[] readItems(ConfigurationSection section, int size) {
        ItemStack[] items = new ItemStack[size];
        if (section == null) return items;
        for (String key : section.getKeys(false)) {
            try {
                int slot = Integer.parseInt(key);
                if (slot >= 0 && slot < size) items[slot] = codec.read(section, key);
            } catch (NumberFormatException ignored) {
            }
        }
        return items;
    }

    /** The player's snapshot ids, newest first. */
    List<String> history(UUID player) {
        String[] names = folder(player).list((dir, name) -> name.endsWith(".yml") && name.matches("\\d{13}-[A-Z_]+\\.yml"));
        List<String> ids = new ArrayList<>();
        if (names != null) for (String name : names) ids.add(name.substring(0, name.length() - 4));
        Collections.sort(ids, Collections.reverseOrder());
        return ids;
    }

    Snapshot load(UUID player, String id) throws IOException {
        if (!id.matches("\\d{13}-[A-Z_]+")) throw new IOException("bad snapshot id " + id);
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(new File(folder(player), id + ".yml"));
        } catch (InvalidConfigurationException invalid) {
            throw new IOException(invalid.getMessage(), invalid);
        }
        return new Snapshot(id, player, yaml.getString("name", player.toString()), yaml.getString("reason", "UNKNOWN"),
                yaml.getLong("created"), yaml.getString("world", ""), yaml.getDouble("x"), yaml.getDouble("y"), yaml.getDouble("z"),
                (float) yaml.getDouble("yaw"), (float) yaml.getDouble("pitch"), yaml.getInt("level"), (float) yaml.getDouble("exp"),
                yaml.getInt("total"), yaml.getInt("held", -1), readItems(yaml.getConfigurationSection("storage"), 36),
                readItems(yaml.getConfigurationSection("armor"), 4), yaml.contains("offhand") ? codec.read(yaml, "offhand") : null,
                readItems(yaml.getConfigurationSection("ender"), 27));
    }

    /** Keeps the newest {@code max-snapshots-per-player} and drops those older than {@code retention-days}. */
    void prune(UUID player, long now) {
        List<String> ids = history(player);
        for (int i = 0; i < ids.size(); i++) {
            long created = Long.parseLong(ids.get(i).substring(0, 13));
            boolean tooOld = retentionMillis > 0 && now - created > retentionMillis;
            if (i >= maxPerPlayer || tooOld) {
                File file = new File(folder(player), ids.get(i) + ".yml");
                if (!file.delete() && file.exists()) plugin.getLogger().warning("Could not delete old snapshot " + file);
            }
        }
    }

    /** The owner of a history named {@code name}, from their folders' newest snapshots; null when unknown. */
    UUID findOwner(String name) {
        File[] folders = root.listFiles(File::isDirectory);
        if (folders == null) return null;
        for (File folder : folders) {
            UUID id;
            try {
                id = UUID.fromString(folder.getName());
            } catch (IllegalArgumentException notAPlayer) {
                continue;
            }
            List<String> ids = history(id);
            if (ids.isEmpty()) continue;
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new File(folder, ids.get(0) + ".yml"));
            if (name.equalsIgnoreCase(yaml.getString("name", ""))) return id;
        }
        return null;
    }

    // -- Restoring --------------------------------------------------------------------------------

    /** Replaces {@code part} of the online player with the snapshot's. */
    void apply(Player target, Snapshot snapshot, Part part) {
        PlayerInventory inventory = target.getInventory();
        if (part == Part.ALL || part == Part.INVENTORY) {
            for (int slot = 0; slot < 36; slot++) inventory.setItem(slot, clone(snapshot.storage[slot]));
            if (snapshot.heldSlot >= 0 && snapshot.heldSlot < 9) inventory.setHeldItemSlot(snapshot.heldSlot);
        }
        if (part == Part.ALL || part == Part.ARMOR) {
            ItemStack[] armor = new ItemStack[4];
            for (int i = 0; i < 4; i++) armor[i] = clone(snapshot.armor[i]);
            inventory.setArmorContents(armor);
            inventory.setItemInOffHand(clone(snapshot.offhand));
        }
        if (part == Part.ALL || part == Part.XP) {
            target.setTotalExperience(Math.max(0, snapshot.total));
            target.setLevel(Math.max(0, snapshot.level));
            target.setExp(Math.max(0F, Math.min(0.9999F, snapshot.exp)));
        }
        if (part == Part.ALL || part == Part.ENDER) {
            ItemStack[] ender = new ItemStack[target.getEnderChest().getSize()];
            for (int i = 0; i < Math.min(ender.length, snapshot.ender.length); i++) ender[i] = clone(snapshot.ender[i]);
            target.getEnderChest().setContents(ender);
        }
        target.updateInventory();
    }

    private static ItemStack clone(ItemStack item) {
        return item == null ? null : item.clone();
    }

    /** Restores to the owner now, or queues it for their next join; tells the actor and the owner. */
    void restore(CommandSender actor, Snapshot snapshot, Part part) {
        Player owner = plugin.getServer().getPlayer(snapshot.player);
        if (owner == null) {
            try {
                queue(snapshot, part);
            } catch (IOException failure) {
                messages.send(actor, "restore.failed", "{prefix} &cThe snapshot could not be loaded or saved. Nothing changed.");
                return;
            }
            messages.send(actor, "restore.queued",
                    "{prefix} &e{player} &eis offline; the restore of their &f{parts} &eis applied when they next join.",
                    "{player}", snapshot.name, "{parts}", part.label);
            return;
        }
        owner.closeInventory();
        apply(owner, snapshot, part);
        plugin.getLogger().info("Restore by " + actor.getName() + " for " + snapshot.player + " parts=" + part + " snapshot=" + snapshot.id);
        messages.send(owner, "restore.applied", "{prefix} &aYour &f{parts} &awas restored from the &f{reason} &asnapshot of &f{time}&a.",
                "{parts}", part.label, "{reason}", snapshot.reason.toLowerCase(Locale.ROOT).replace('_', ' '),
                "{time}", formatTime(snapshot.createdAt));
        if (!(actor instanceof Player) || !((Player) actor).getUniqueId().equals(snapshot.player)) {
            messages.send(actor, "restore.applied-other", "{prefix} &aRestored &f{player}&a's &f{parts}&a.",
                    "{player}", snapshot.name, "{parts}", part.label);
        }
    }

    File pendingFile(UUID player) {
        return new File(new File(root, "pending"), player + ".yml");
    }

    void queue(Snapshot snapshot, Part part) throws IOException {
        File file = pendingFile(snapshot.player);
        YamlConfiguration yaml = file.exists() ? YamlConfiguration.loadConfiguration(file) : new YamlConfiguration();
        List<String> queued = new ArrayList<>(yaml.getStringList("restores"));
        queued.add(snapshot.id + " " + part.name());
        yaml.set("restores", queued);
        File folder = file.getParentFile();
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("cannot create " + folder);
        yaml.save(file);
    }

    /**
     * Applies the restores staff queued while the player was away, in order. The queue file is removed
     * before anything is applied, so a crash part-way can never apply a restore twice.
     */
    void applyPending(Player player) {
        File file = pendingFile(player.getUniqueId());
        if (!file.exists()) return;
        List<String> queued = YamlConfiguration.loadConfiguration(file).getStringList("restores");
        if (!file.delete()) {
            plugin.getLogger().warning("Could not clear the restore queue " + file + "; leaving it for the next join.");
            return;
        }
        Set<String> parts = new LinkedHashSet<>();
        for (String entry : queued) {
            String[] words = entry.split(" ");
            try {
                Snapshot snapshot = load(player.getUniqueId(), words[0]);
                Part part = Part.valueOf(words.length > 1 ? words[1] : "ALL");
                apply(player, snapshot, part);
                parts.add(part.label);
            } catch (IOException | IllegalArgumentException failure) {
                plugin.getLogger().warning("Queued restore " + entry + " for " + player.getName() + " could not be applied: " + failure);
            }
        }
        if (!parts.isEmpty()) {
            messages.send(player, "restore.pending-applied", "{prefix} &aStaff restored your &f{parts} &awhile you were away.",
                    "{parts}", String.join(", ", parts));
        }
    }

    static String formatTime(long millis) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date(millis));
    }

    // -- /restore ---------------------------------------------------------------------------------

    boolean execute(CommandSender sender, String[] args) {
        if (!(sender instanceof Player)) {
            messages.send(sender, "player-only", "{prefix} &cThis command can only be used by players.");
            return true;
        }
        Player viewer = (Player) sender;
        if (!viewer.hasPermission(PERMISSION)) return refuse(viewer);
        if (args.length > 1) return false;
        UUID owner;
        String name;
        if (args.length == 0 || args[0].equalsIgnoreCase(viewer.getName())) {
            owner = viewer.getUniqueId();
            name = viewer.getName();
        } else {
            if (!viewer.hasPermission(PERMISSION_OTHERS)) return refuse(viewer);
            Player online = findPlayer.apply(sender, args[0]);
            owner = online != null ? online.getUniqueId() : findOwner(args[0]);
            name = online != null ? online.getName() : args[0];
            if (owner == null) {
                messages.send(viewer, "restore.empty", "{prefix} &7There are no saved snapshots for &f{player}&7.", "{player}", args[0]);
                return true;
            }
        }
        if (history(owner).isEmpty()) {
            messages.send(viewer, "restore.empty", "{prefix} &7There are no saved snapshots for &f{player}&7.", "{player}", name);
            return true;
        }
        openHistory(viewer, owner, name, 0);
        return true;
    }

    List<String> complete(CommandSender sender, String[] args, String prefix) {
        if (args.length != 1 || !sender.hasPermission(PERMISSION_OTHERS)) return Collections.emptyList();
        List<String> names = new ArrayList<>();
        for (Player online : plugin.getServer().getOnlinePlayers()) {
            if (canSee.test(sender, online) && online.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) names.add(online.getName());
        }
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    private boolean refuse(CommandSender sender) {
        messages.send(sender, "no-permission", "{prefix} &cYou don't have permission to use &f/{cmd}&c.", "{cmd}", "restore");
        return true;
    }

    // -- Menus ------------------------------------------------------------------------------------

    private interface Menu extends InventoryHolder {}

    private static final class HistoryMenu implements Menu {
        final UUID owner;
        final String name;
        final int page;
        final List<String> shown;
        Inventory inventory;

        HistoryMenu(UUID owner, String name, int page, List<String> shown) {
            this.owner = owner;
            this.name = name;
            this.page = page;
            this.shown = shown;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private static final class PanelMenu implements Menu {
        final Snapshot snapshot;
        final int page;
        final boolean ender;
        Inventory inventory;

        PanelMenu(Snapshot snapshot, int page, boolean ender) {
            this.snapshot = snapshot;
            this.page = page;
            this.ender = ender;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    static final int PREVIOUS = 45, INFO = 49, NEXT = 53;
    static final int RESTORE_ALL = 45, INVENTORY_ONLY = 46, ARMOR_ONLY = 47, XP_ONLY = 48, SNAPSHOT_INFO = 49,
            TELEPORT = 50, ENDER = 51, BACK = 53;
    static final int ENDER_RESTORE = 27, ENDER_BACK = 35;

    void openHistory(Player viewer, UUID owner, String name, int page) {
        List<String> ids = history(owner);
        int pages = Math.max(1, (ids.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int shownPage = Math.max(0, Math.min(page, pages - 1));
        List<String> shown = ids.subList(shownPage * PAGE_SIZE, Math.min(ids.size(), (shownPage + 1) * PAGE_SIZE));
        HistoryMenu menu = new HistoryMenu(owner, name, shownPage, new ArrayList<>(shown));
        Inventory inventory = plugin.getServer().createInventory(menu, 54, title("Restore: " + name));
        menu.inventory = inventory;
        for (int i = 0; i < shown.size(); i++) {
            String id = shown.get(i);
            String reason = id.substring(14);
            inventory.setItem(i, icon(reasonIcon(reason), "§e" + reason.toLowerCase(Locale.ROOT).replace('_', ' '),
                    Arrays.asList("§7Taken: §f" + formatTime(Long.parseLong(id.substring(0, 13))), "§aClick to open")));
        }
        if (shownPage > 0) inventory.setItem(PREVIOUS, icon(new String[]{"ARROW"}, "§aPrevious page",
                Collections.singletonList("§7Page " + shownPage)));
        inventory.setItem(INFO, icon(new String[]{"BOOK"}, "§ePage " + (shownPage + 1) + " of " + pages,
                Arrays.asList("§7" + ids.size() + " snapshot(s) of " + name, "§7Newest first")));
        if (shownPage + 1 < pages) inventory.setItem(NEXT, icon(new String[]{"ARROW"}, "§aNext page",
                Collections.singletonList("§7Page " + (shownPage + 2))));
        viewer.openInventory(inventory);
    }

    void openPanel(Player viewer, Snapshot snapshot, int page) {
        PanelMenu menu = new PanelMenu(snapshot, page, false);
        Inventory inventory = plugin.getServer().createInventory(menu, 54,
                title(snapshot.reason.toLowerCase(Locale.ROOT).replace('_', ' ') + ": " + snapshot.name));
        menu.inventory = inventory;
        // Like the player's own inventory screen: the 27 storage slots, then the hotbar, then armour.
        for (int slot = 9; slot < 36; slot++) inventory.setItem(slot - 9, clone(snapshot.storage[slot]));
        for (int slot = 0; slot < 9; slot++) inventory.setItem(27 + slot, clone(snapshot.storage[slot]));
        for (int i = 0; i < 4; i++) inventory.setItem(36 + i, clone(snapshot.armor[3 - i])); // helmet first
        inventory.setItem(40, clone(snapshot.offhand));
        String owner = snapshot.name;
        boolean own = viewer.getUniqueId().equals(snapshot.player);
        boolean online = plugin.getServer().getPlayer(snapshot.player) != null;
        String to = own ? "yourself" : owner;
        inventory.setItem(RESTORE_ALL, icon(new String[]{"CHEST"}, "§aRestore everything to " + to,
                Arrays.asList("§7Inventory, armor, offhand, main hand,", "§7experience and ender chest",
                        own || online ? "§7Online now" : "§eOffline: applied when they next join")));
        inventory.setItem(INVENTORY_ONLY, icon(new String[]{"CHEST_MINECART", "STORAGE_MINECART"}, "§bRestore inventory only",
                Arrays.asList("§7To §f" + owner + "§7: the 36 storage slots", "§7and the main hand")));
        inventory.setItem(ARMOR_ONLY, icon(new String[]{"IRON_CHESTPLATE"}, "§bRestore armor and offhand only",
                Collections.singletonList("§7To §f" + owner)));
        inventory.setItem(XP_ONLY, icon(new String[]{"EXPERIENCE_BOTTLE", "EXP_BOTTLE"}, "§eRestore experience only",
                Collections.singletonList("§7To §f" + owner + "§7: level " + snapshot.level)));
        inventory.setItem(SNAPSHOT_INFO, icon(new String[]{"PAPER"}, "§f" + snapshot.reason.toLowerCase(Locale.ROOT).replace('_', ' ') + " snapshot",
                Arrays.asList("§7Taken: §f" + formatTime(snapshot.createdAt),
                        "§7World: §f" + snapshot.world + " §7(" + (int) Math.floor(snapshot.x) + ", " + (int) Math.floor(snapshot.y)
                                + ", " + (int) Math.floor(snapshot.z) + ")",
                        "§7Level: §f" + snapshot.level, "§8Read-only")));
        inventory.setItem(TELEPORT, icon(new String[]{"ENDER_PEARL"}, "§dTeleport to the snapshot location",
                Collections.singletonList("§7" + snapshot.world)));
        inventory.setItem(ENDER, icon(new String[]{"ENDER_CHEST"}, "§bEnder chest", Collections.singletonList("§7View and restore")));
        inventory.setItem(BACK, icon(new String[]{"ARROW"}, "§cBack", Collections.singletonList("§7Return to the history")));
        viewer.openInventory(inventory);
    }

    void openEnder(Player viewer, Snapshot snapshot, int page) {
        PanelMenu menu = new PanelMenu(snapshot, page, true);
        Inventory inventory = plugin.getServer().createInventory(menu, 36, title("Ender chest: " + snapshot.name));
        menu.inventory = inventory;
        for (int i = 0; i < 27; i++) inventory.setItem(i, clone(snapshot.ender[i]));
        inventory.setItem(ENDER_RESTORE, icon(new String[]{"ENDER_CHEST"}, "§aRestore ender chest to "
                        + (viewer.getUniqueId().equals(snapshot.player) ? "yourself" : snapshot.name),
                Collections.singletonList("§7Replaces their ender chest with this one")));
        inventory.setItem(ENDER_BACK, icon(new String[]{"ARROW"}, "§cBack", Collections.singletonList("§7Return to the restore panel")));
        viewer.openInventory(inventory);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (event.getView() == null || event.getView().getTopInventory() == null) return;
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (!(holder instanceof Menu) || !(event.getWhoClicked() instanceof Player)) return;
        event.setCancelled(true);
        final Player viewer = (Player) event.getWhoClicked();
        final int raw = event.getRawSlot();
        if (raw < 0 || raw >= event.getView().getTopInventory().getSize()) return;
        if (holder instanceof HistoryMenu) {
            final HistoryMenu menu = (HistoryMenu) holder;
            if (!allowed(viewer, menu.owner)) return;
            if (raw < menu.shown.size()) {
                later(viewer, () -> {
                    try {
                        openPanel(viewer, load(menu.owner, menu.shown.get(raw)), menu.page);
                    } catch (IOException failure) {
                        messages.send(viewer, "restore.unreadable", "{prefix} &cThat snapshot can't be read on this server: {reason}",
                                "{reason}", String.valueOf(failure.getMessage()));
                    }
                });
            } else if (raw == PREVIOUS && menu.page > 0) {
                later(viewer, () -> openHistory(viewer, menu.owner, menu.name, menu.page - 1));
            } else if (raw == NEXT) {
                later(viewer, () -> openHistory(viewer, menu.owner, menu.name, menu.page + 1));
            }
            return;
        }
        final PanelMenu menu = (PanelMenu) holder;
        final Snapshot snapshot = menu.snapshot;
        if (!allowed(viewer, snapshot.player)) return;
        if (menu.ender) {
            if (raw == ENDER_RESTORE) later(viewer, () -> restore(viewer, snapshot, Part.ENDER));
            else if (raw == ENDER_BACK) later(viewer, () -> openPanel(viewer, snapshot, menu.page));
            return;
        }
        switch (raw) {
            case RESTORE_ALL: later(viewer, () -> restore(viewer, snapshot, Part.ALL)); break;
            case INVENTORY_ONLY: later(viewer, () -> restore(viewer, snapshot, Part.INVENTORY)); break;
            case ARMOR_ONLY: later(viewer, () -> restore(viewer, snapshot, Part.ARMOR)); break;
            case XP_ONLY: later(viewer, () -> restore(viewer, snapshot, Part.XP)); break;
            case TELEPORT: later(viewer, () -> teleport(viewer, snapshot)); break;
            case ENDER: later(viewer, () -> openEnder(viewer, snapshot, menu.page)); break;
            case BACK: later(viewer, () -> openHistory(viewer, snapshot.player, snapshot.name, menu.page)); break;
            default: break;
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView() != null && event.getView().getTopInventory() != null
                && event.getView().getTopInventory().getHolder() instanceof Menu) {
            event.setCancelled(true);
        }
    }

    /** Whether the viewer may still act on this owner's snapshots; closes the menu when not. */
    private boolean allowed(final Player viewer, UUID owner) {
        boolean ok = viewer.hasPermission(PERMISSION) && (viewer.getUniqueId().equals(owner) || viewer.hasPermission(PERMISSION_OTHERS));
        if (!ok) {
            later(viewer, viewer::closeInventory);
            refuse(viewer);
        }
        return ok;
    }

    private void teleport(Player viewer, Snapshot snapshot) {
        World world = plugin.getServer().getWorld(snapshot.world);
        if (world == null) {
            messages.send(viewer, "error.world-not-found", "{prefix} &cWorld &f{world} &cnot found.", "{world}", snapshot.world);
            return;
        }
        viewer.closeInventory();
        if (viewer.teleport(new Location(world, snapshot.x, snapshot.y, snapshot.z, snapshot.yaw, snapshot.pitch))) {
            messages.send(viewer, "restore.teleported", "{prefix} &aTeleported to where the snapshot was taken.");
        }
    }

    private void later(final Player viewer, final Runnable action) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (viewer.isOnline()) action.run();
            });
        } catch (RuntimeException unavailable) {
            action.run();
        }
    }

    /** Inventory titles may not pass 32 characters before 1.13. */
    static String title(String text) {
        return text.length() <= 32 ? text : text.substring(0, 31) + "…";
    }

    private static String[] reasonIcon(String reason) {
        if (reason.startsWith("DEATH")) return new String[]{"SKELETON_SKULL", "SKULL_ITEM"};
        if (reason.startsWith("LOGIN")) return new String[]{"GREEN_BED", "BED"};
        if (reason.startsWith("LOGOUT")) return new String[]{"IRON_DOOR"};
        if (reason.startsWith("AUTOSAVE")) return new String[]{"CLOCK", "WATCH"};
        if (reason.startsWith("WORLD")) return new String[]{"ENDER_EYE", "EYE_OF_ENDER"};
        if (reason.startsWith("GAMEMODE")) return new String[]{"COMMAND_BLOCK", "COMMAND"};
        return new String[]{"PAPER"};
    }

    private static ItemStack icon(String[] names, String display, List<String> lore) {
        Material material = null;
        for (String name : names) {
            material = Material.matchMaterial(name);
            if (material != null) break;
        }
        ItemStack stack = new ItemStack(material == null ? Material.PAPER : material, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(display);
            meta.setLore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }
}
