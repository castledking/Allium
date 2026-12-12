package codes.castled.allium.sign;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.Messages;
import codes.castled.allium.placeholder.PlayerPlaceholders;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.text.TextFormatter;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Sign;
import org.bukkit.block.TileState;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.persistence.PersistentDataType;

import java.util.Arrays;
import java.lang.reflect.Method;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** Owns the chat editor and renders the indexed, loaded sign faces for nearby clients. */
public final class DynamicSigns implements SpecCommandHandler, Listener, AutoCloseable {
    private static final String USAGE = CoreCommandSpecs.DSIGN.selfUsage();
    private static final List<String> ACTIONS = List.of("create", "edit", "remove", "line", "interval", "range", "mode");
    static final String PLACEHOLDERS = "allium.sign.placeholderapi";
    private static final Pattern TOKEN = Pattern.compile("%[^%\\r\\n]+%");
    private static final Method SEND_UPDATE = sendUpdateMethod();

    private record ChunkKey(UUID world, int x, int z) {}

    private record Position(UUID world, int x, int y, int z) {
        static Position of(Location location) {
            return new Position(location.getWorld().getUID(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
        }

        ChunkKey chunk() { return new ChunkKey(world, x >> 4, z >> 4); }

        double distanceSquared(Location location) {
            double dx = x + 0.5 - location.getX(), dy = y + 0.5 - location.getY(), dz = z + 0.5 - location.getZ();
            return dx * dx + dy * dy + dz * dz;
        }
    }

    private record Editor(Position position, Side side, UUID id) {}
    private record Paint(DynamicSign definition, long next, List<String> lines) {}

    private final class Playback {
        final DynamicSign definition;
        private Paint shared;

        Playback(DynamicSign definition) { this.definition = definition; }

        Paint paint(Player viewer, long now) {
            if (definition.individual()) return resolve(definition, viewer, now);
            synchronized (this) {
                if (shared == null || shared.next - now <= 0) shared = resolve(definition, null, now);
                return shared;
            }
        }
    }

    private final PluginStart plugin;
    private final Map<ChunkKey, ConcurrentHashMap<Position, Map<Side, Playback>>> chunks = new ConcurrentHashMap<>();
    private final Map<UUID, Editor> editors = new ConcurrentHashMap<>();
    private final Map<UUID, Map<Position, Map<Side, Paint>>> viewers = new ConcurrentHashMap<>();
    private TaskHandle timer = TaskHandle.NONE;
    private volatile boolean closed;
    private final AtomicBoolean updateFailed = new AtomicBoolean();

    public DynamicSigns(PluginStart plugin) {
        this.plugin = plugin;
    }

    public void enable() {
        if (SEND_UPDATE == null) return;
        plugin.getServer().getPluginManager().registerEvents(this, PluginStart.bukkitPlugin(plugin));
        for (World world : plugin.getServer().getWorlds()) {
            for (Chunk chunk : world.getLoadedChunks()) {
                atChunk(world, chunk.getX(), chunk.getZ(), () -> loadChunk(chunk));
            }
        }
        timer = plugin.getScheduler().repeatOnServer(() -> {
            if (closed) return false;
            if (!chunks.isEmpty() || !viewers.isEmpty()) {
                for (Player viewer : plugin.getServer().getOnlinePlayers()) {
                    UtilitySupport.onOwner(plugin, viewer, () -> refresh(viewer));
                }
            }
            return true;
        }, 500, 500);
    }

    @Override
    public void close() {
        closed = true;
        timer.cancel();
        HandlerList.unregisterAll(this);
        chunks.clear();
        editors.clear();
        viewers.clear();
    }

    @Override public CommandSpec spec() { return CoreCommandSpecs.DSIGN; }

    @Override public void execute(BukkitCommandContext context) {
        if (closed || SEND_UPDATE == null) {
            context.sender().sendMessage("§cDynamic signs require the signs module and Bukkit 1.20.1 or later.");
            return;
        }
        if (!(context.sender() instanceof Player player)) {
            UtilitySupport.send(plugin, context.sender(), Messages.PLAYER_ONLY);
            return;
        }
        String[] args = context.args();
        String action = args.length == 0 ? "edit" : args[0].toLowerCase(Locale.ROOT);
        if (!ACTIONS.contains(action)) {
            context.sendInvalidArgs(USAGE);
            return;
        }
        World world = player.getWorld();
        if (Set.of("create", "edit", "remove").contains(action)) {
            if (args.length > 1) {
                context.sendInvalidArgs(USAGE);
                return;
            }
            var block = player.getTargetBlockExact(6);
            if (block == null) {
                UtilitySupport.send(plugin, player, Messages.EDIT_SIGN_TARGET);
                return;
            }
            Location eye = player.getEyeLocation();
            Position position = Position.of(block.getLocation());
            atChunk(world, position.x >> 4, position.z >> 4, () -> open(player, world, position, eye, action));
            return;
        }
        Editor editor = editors.get(player.getUniqueId());
        if (editor == null || !editor.position.world.equals(world.getUID())
                || editor.position.distanceSquared(player.getLocation()) > 64) {
            tell(player, "§cLook at the sign and run /dsign edit to reopen its editor.");
            return;
        }
        boolean placeholders = player.hasPermission(PLACEHOLDERS);
        atChunk(world, editor.position.x >> 4, editor.position.z >> 4, () -> change(player, world, editor, action, args, placeholders));
    }

    private void open(Player player, World world, Position position, Location eye, String action) {
        if (!(world.getBlockAt(position.x, position.y, position.z).getState() instanceof Sign sign)) {
            reply(player, Messages.EDIT_SIGN_TARGET);
            return;
        }
        Side side = SignService.facing(sign, eye);
        if (!canEdit(player, sign, side)) return;
        DynamicSign existing = read(sign, side);
        if (action.equals("remove")) {
            if (existing == null) {
                tell(player, "§cThat sign face has no dynamic sign.");
            } else if (save(sign, side, null)) {
                editors.remove(player.getUniqueId());
                tell(player, "§aDynamic sign removed.");
            }
            return;
        }
        if (existing == null) {
            if (!action.equals("create")) {
                tell(player, "§cRun /dsign create to make this face dynamic.");
                return;
            }
            existing = DynamicSign.create();
            if (!save(sign, side, existing)) return;
        }
        editors.put(player.getUniqueId(), new Editor(position, side, existing.id()));
        show(player, existing, side);
    }

    private boolean canEdit(Player player, Sign sign, Side side) {
        if (SignService.waxed(sign) || SignService.hasActionSign(plugin, sign, side)) {
            reply(player, Messages.EDIT_SIGN_LOCKED);
            return false;
        }
        var protection = plugin.getProtectionService();
        if (protection != null && !protection.checkBlockBreak(player, sign.getLocation(), "dsign", null).allowed()) {
            reply(player, Messages.BLOCK_TOOL_DENIED);
            return false;
        }
        return true;
    }

    private void change(Player player, World world, Editor editor, String action, String[] args, boolean placeholders) {
        Position pos = editor.position;
        if (!(world.getBlockAt(pos.x, pos.y, pos.z).getState() instanceof Sign sign)) {
            reply(player, Messages.EDIT_SIGN_TARGET);
            return;
        }
        DynamicSign original = read(sign, editor.side);
        if (original == null || !original.id().equals(editor.id)) {
            tell(player, "§cThis sign has changed. Run /dsign edit again.");
            return;
        }
        if (!canEdit(player, sign, editor.side)) return;
        try {
            DynamicSign next = edited(original, action, args, placeholders);
            if (save(sign, editor.side, next)) show(player, next, editor.side);
        } catch (IllegalArgumentException invalid) {
            tell(player, "§c" + invalid.getMessage());
        }
    }

    static DynamicSign edited(DynamicSign original, String action, String[] args, boolean placeholders) {
        return switch (action) {
            case "line" -> {
                int line = number(args, 1, 4, "/dsign line <1–4> [text]");
                String text = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                if (!placeholders && TOKEN.matcher(text).find()) {
                    throw new IllegalArgumentException("Sign placeholders require " + PLACEHOLDERS + ".");
                }
                yield original.withLine(line - 1, text);
            }
            case "interval" -> new DynamicSign(original.id(), original.lines(),
                    setting(args, DynamicSign.MAX_INTERVAL, "/dsign interval <1–300 seconds>"), original.range(), original.individual());
            case "range" -> new DynamicSign(original.id(), original.lines(), original.interval(),
                    setting(args, DynamicSign.MAX_RANGE, "/dsign range <1–64 blocks>"), original.individual());
            case "mode" -> {
                if (args.length != 2 || !Set.of("individual", "shared").contains(args[1].toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("Use /dsign mode <individual|shared>.");
                }
                yield new DynamicSign(original.id(), original.lines(), original.interval(), original.range(), args[1].equalsIgnoreCase("individual"));
            }
            default -> throw new IllegalArgumentException("Use " + USAGE + ".");
        };
    }

    private static int setting(String[] args, int max, String usage) {
        if (args.length != 2) throw new IllegalArgumentException("Use " + usage + ".");
        return number(args, 1, max, usage);
    }

    private static int number(String[] args, int min, int max, String usage) {
        if (args.length >= 2) {
            try {
                int value = Integer.parseInt(args[1]);
                if (value >= min && value <= max) return value;
            } catch (NumberFormatException ignored) { }
        }
        throw new IllegalArgumentException("Use " + usage + ".");
    }

    private void reply(Player player, Messages message) {
        UtilitySupport.onOwner(plugin, player, () -> UtilitySupport.send(plugin, player, message));
    }

    private void tell(Player player, String message) {
        UtilitySupport.onOwner(plugin, player, () -> player.sendMessage(message));
    }

    private void show(Player player, DynamicSign sign, Side side) {
        UtilitySupport.onOwner(plugin, player, () -> {
            player.sendMessage("§dDynamic sign §7(" + side.name().toLowerCase(Locale.ROOT) + ")");
            for (int i = 0; i < 4; i++) {
                String text = sign.lines().get(i);
                var row = option("[Line " + (i + 1) + "]", ClickEvent.Action.SUGGEST_COMMAND, "/dsign line " + (i + 1) + " " + text);
                row.addExtra(new TextComponent(text.isEmpty() ? "  —" : "  " + text));
                player.spigot().sendMessage(row);
            }
            var settings = option("[Interval " + sign.interval() + "s]", ClickEvent.Action.SUGGEST_COMMAND, "/dsign interval " + sign.interval());
            settings.addExtra(" ");
            settings.addExtra(option("[Range " + sign.range() + "]", ClickEvent.Action.SUGGEST_COMMAND, "/dsign range " + sign.range()));
            settings.addExtra(" ");
            settings.addExtra(option(sign.individual() ? "[Per player]" : "[Shared]", ClickEvent.Action.RUN_COMMAND,
                    "/dsign mode " + (sign.individual() ? "shared" : "individual")));
            player.spigot().sendMessage(settings);
        });
    }

    private static TextComponent option(String label, ClickEvent.Action action, String command) {
        var component = new TextComponent(label);
        component.setColor(ChatColor.AQUA);
        component.setClickEvent(new ClickEvent(action, command));
        return component;
    }

    static NamespacedKey key(PluginStart plugin, Side side) {
        return new NamespacedKey(PluginStart.bukkitPlugin(plugin), "dsign_" + side.name().toLowerCase(Locale.ROOT));
    }

    static boolean managed(PluginStart plugin, Sign sign, Side side) {
        return sign.getPersistentDataContainer().has(key(plugin, side), PersistentDataType.STRING);
    }

    private DynamicSign read(Sign sign, Side side) {
        return DynamicSign.decode(sign.getPersistentDataContainer().get(key(plugin, side), PersistentDataType.STRING));
    }

    private boolean save(Sign sign, Side side, DynamicSign definition) {
        var data = sign.getPersistentDataContainer();
        if (definition == null) data.remove(key(plugin, side));
        else data.set(key(plugin, side), PersistentDataType.STRING, definition.encode());
        if (!sign.update(false, false)) return false;
        index(sign);
        return true;
    }

    private void index(Sign sign) {
        Map<Side, Playback> faces = new EnumMap<>(Side.class);
        for (Side side : Side.values()) {
            DynamicSign definition = read(sign, side);
            if (definition != null) faces.put(side, new Playback(definition));
        }
        Position position = Position.of(sign.getLocation());
        if (faces.isEmpty()) {
            forget(position);
            return;
        }
        chunks.computeIfAbsent(position.chunk(), ignored -> new ConcurrentHashMap<>()).put(position, Map.copyOf(faces));
    }

    private void forget(Position pos) {
        chunks.computeIfPresent(pos.chunk(), (key, entries) -> {
            entries.remove(pos);
            return entries.isEmpty() ? null : entries;
        });
    }

    private void loadChunk(Chunk chunk) {
        for (var state : chunk.getTileEntities()) {
            if (state instanceof Sign sign) index(sign);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void load(ChunkLoadEvent event) { loadChunk(event.getChunk()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void unload(ChunkUnloadEvent event) {
        Chunk chunk = event.getChunk();
        chunks.remove(new ChunkKey(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ()));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void broken(BlockBreakEvent event) {
        if (event.getBlock().getState() instanceof Sign) forget(Position.of(event.getBlock().getLocation()));
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        viewers.remove(id);
        editors.remove(id);
    }

    private void refresh(Player player) {
        if (closed || !player.isOnline()) return;
        Location location = player.getLocation();
        World world = player.getWorld();
        UUID id = player.getUniqueId();
        long now = System.nanoTime();
        var previous = viewers.computeIfAbsent(id, ignored -> new ConcurrentHashMap<>());
        Set<Position> nearby = new HashSet<>();
        int radius = DynamicSign.MAX_RANGE / 16;
        var center = Position.of(location).chunk();
        for (int x = center.x - radius; x <= center.x + radius; x++) {
            for (int z = center.z - radius; z <= center.z + radius; z++) {
                var entries = chunks.get(new ChunkKey(center.world, x, z));
                if (entries == null) continue;
                entries.forEach((pos, faces) -> {
                    Map<Side, Paint> next = new EnumMap<>(Side.class);
                    Map<Side, Paint> before = previous.getOrDefault(pos, Map.of());
                    double distance = pos.distanceSquared(location);
                    faces.forEach((side, playback) -> {
                        DynamicSign definition = playback.definition;
                        if (distance <= (double) definition.range() * definition.range()) {
                            Paint cached = before.get(side);
                            next.put(side, cached != null && cached.definition.equals(definition) && cached.next - now > 0
                                    ? cached : playback.paint(player, now));
                        }
                    });
                    if (!next.isEmpty()) {
                        nearby.add(pos);
                        if (!next.equals(before)) {
                            var scheduled = Map.copyOf(next);
                            previous.put(pos, scheduled);
                            send(player, world, pos, scheduled, previous);
                        }
                    }
                });
            }
        }
        for (Position pos : previous.keySet()) {
            if (nearby.contains(pos)) continue;
            previous.remove(pos);
            if (pos.world.equals(center.world)) send(player, world, pos, Map.of(), previous);
        }
        if (previous.isEmpty()) viewers.remove(id, previous);
    }

    private Paint resolve(DynamicSign sign, Player viewer, long now) {
        List<String> lines = sign.lines().stream().map(line -> {
            String filled = PlayerPlaceholders.fill(plugin, viewer, line);
            int length = filled.length();
            if (length > 384) filled = filled.substring(0, Character.isHighSurrogate(filled.charAt(383)) ? 383 : 384);
            return TextFormatter.toLegacy(filled.replace('\n', ' ').replace('\r', ' '));
        }).toList();
        return new Paint(sign, now + TimeUnit.SECONDS.toNanos(sign.interval()), lines);
    }

    private void send(Player player, World world, Position pos, Map<Side, Paint> paint,
                      Map<Position, Map<Side, Paint>> viewed) {
        atChunk(world, pos.x >> 4, pos.z >> 4, () -> {
            if (!(world.getBlockAt(pos.x, pos.y, pos.z).getState() instanceof Sign snapshot)) {
                forget(pos);
                return;
            }
            for (var entry : paint.entrySet()) {
                if (!entry.getValue().definition.equals(read(snapshot, entry.getKey()))) return;
                var side = snapshot.getSide(entry.getKey());
                for (int i = 0; i < 4; i++) side.setLine(i, entry.getValue().lines.get(i));
            }
            for (Side side : Side.values()) snapshot.getPersistentDataContainer().remove(key(plugin, side));
            Location destination = snapshot.getLocation();
            UtilitySupport.onOwner(plugin, player, () -> {
                if (!closed && player.isOnline() && player.getWorld().equals(world)
                        && paint.equals(viewed.getOrDefault(pos, Map.of()))) {
                    sendUpdate(player, destination, snapshot);
                }
            });
        });
    }

    private static Method sendUpdateMethod() {
        try {
            return Player.class.getMethod("sendBlockUpdate", Location.class, TileState.class);
        } catch (NoSuchMethodException unavailable) {
            return null;
        }
    }

    private void sendUpdate(Player player, Location destination, Sign snapshot) {
        try {
            SEND_UPDATE.invoke(player, destination, snapshot);
        } catch (ReflectiveOperationException | LinkageError failed) {
            if (updateFailed.compareAndSet(false, true)) {
                plugin.logger().warning("Dynamic sign update failed: " + failed);
            }
        }
    }

    private void atChunk(World world, int x, int z, Runnable task) {
        Runnable loaded = () -> { if (!closed && world.isChunkLoaded(x, z)) task.run(); };
        if (BukkitServerThread.isFolia()) {
            var region = BukkitServerThread.region(plugin, world, x, z);
            if (!region.isServerThread()) {
                plugin.getScheduler().runOn(region, loaded, () -> {}, 0);
                return;
            }
        }
        loaded.run();
    }
}
