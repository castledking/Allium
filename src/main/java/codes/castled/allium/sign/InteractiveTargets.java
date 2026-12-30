package codes.castled.allium.sign;

import codes.castled.allium.PluginStart;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskScheduler;
import codes.castled.allium.text.TextFormatter;
import org.bukkit.FluidCollisionMode;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataContainer;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import static org.bukkit.persistence.PersistentDataType.STRING;

/** A face can have independent display and click behavior. Never execute text read from a sign. */
final class InteractiveTargets implements Listener {
    private static final List<String> NO_ARGS = List.of("", "", "");
    private final PluginStart plugin;
    private final InteractiveCommands commands;
    private final NamespacedKey entityKey;

    InteractiveTargets(PluginStart plugin, InteractiveCommands commands) {
        this.plugin = plugin;
        this.commands = commands;
        entityKey = key("ic_entity");
    }

    private NamespacedKey key(String value) {
        return new NamespacedKey(PluginStart.bukkitPlugin(plugin), value);
    }

    private NamespacedKey key(Block block, Side side) {
        return key("ic_" + (block.getX() & 15) + "_" + block.getY() + "_" + (block.getZ() & 15)
                + (side == null ? "" : "_" + side.name().toLowerCase(Locale.ROOT)));
    }

    private NamespacedKey stamp(Side side) {
        return key("ic_stamp_" + side.name().toLowerCase(Locale.ROOT));
    }

    record Binding(InteractiveCommand command, List<String> args, boolean fromSign) {
        Binding {
            for (var action : command.actions()) InteractiveCommand.substitute(action.text(), args);
        }

        String encode(String identity) {
            return String.join("|", identity, command.name(), command.id().toString(), fromSign ? "public" : "staff",
                    args.get(0), args.get(1), args.get(2));
        }

        static Binding read(String raw, String identity, java.util.function.Function<String, InteractiveCommand> lookup) {
            if (raw == null || identity == null) return null;
            String[] parts = raw.split("\\|", -1);
            if (parts.length != 7 || !identity.equals(parts[0])) return null;
            var command = lookup.apply(parts[1]);
            if (command == null || !command.id().toString().equals(parts[2])) return null;
            boolean fromSign = parts[3].equals("public");
            if (fromSign ? !command.published() : !parts[3].equals("staff")) return null;
            try {
                return new Binding(command, InteractiveCommand.arguments(parts[4], parts[5], parts[6]), fromSign);
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }
    }

    private Binding binding(Block block, Sign sign, Side side) {
        String raw = block.getChunk().getPersistentDataContainer().get(key(block, side), STRING);
        if (raw == null) return null;
        String identity = sign == null ? block.getType().name() : sign.getPersistentDataContainer().get(stamp(side), STRING);
        return Binding.read(raw, identity, commands::find);
    }

    boolean managed(Sign sign, Side side) {
        return !commands.empty() && sign.getPersistentDataContainer().has(stamp(side), STRING)
                && binding(sign.getBlock(), sign, side) != null;
    }

    void bind(Player player, InteractiveCommand command, String target) {
        Binding next = command == null ? null : new Binding(command, NO_ARGS, false);
        var protection = plugin.getProtectionService();
        boolean signOnly = command != null && command.actionsFor(0).isEmpty();
        if (target.equals("entity")) {
            if (signOnly) throw new IllegalArgumentException("Line actions need a sign. Aim at a sign and use /icmd bind.");
            var eye = player.getEyeLocation();
            var hit = player.getWorld().rayTrace(eye, eye.getDirection(), 6, FluidCollisionMode.NEVER,
                    true, 0.15, entity -> !(entity instanceof Player));
            var entity = hit == null ? null : hit.getHitEntity();
            if (entity == null) throw new IllegalArgumentException("Aim at a non-player entity within six blocks.");
            if (protection != null && !protection.checkEntityInteraction(player, entity, "ic", null).allowed()) {
                throw new IllegalArgumentException("You cannot edit this entity.");
            }
            var data = entity.getPersistentDataContainer();
            String identity = entity.getUniqueId().toString();
            checkPrevious(player, Binding.read(data.get(entityKey, STRING), identity, commands::find));
            store(data, entityKey, next, identity);
        } else if (target.isEmpty() || target.equals("block")) {
            Block block = player.getTargetBlockExact(6);
            if (block == null) throw new IllegalArgumentException("Aim at a block within six blocks.");
            checkBlock(player, block, null);
            Sign sign = block.getState() instanceof Sign face ? face : null;
            if (signOnly && sign == null) throw new IllegalArgumentException("Aim at a sign for line actions.");
            Side side = sign == null ? null : SignService.facing(sign, player.getEyeLocation());
            if (sign != null && (SignService.waxed(sign) || SignService.hasActionSign(plugin, sign, side))) {
                throw new IllegalArgumentException("This sign face is locked.");
            }
            checkPrevious(player, binding(block, sign, side));
            write(block, sign, side, next);
        } else throw new IllegalArgumentException("Choose block or entity.");
        player.sendMessage(command == null ? "§aUnbound this target." : "§aBound " + command.name() + " to this target.");
    }

    private void checkBlock(Player player, Block block, Event event) {
        var protection = plugin.getProtectionService();
        if (protection != null && !protection.checkBlockBreak(player, block.getLocation(), "ic", event).allowed()) {
            throw new IllegalArgumentException("You cannot edit this block.");
        }
    }

    private void checkPrevious(Player player, Binding previous) {
        if (previous != null) InteractiveCommands.authorize(player, previous.command);
    }

    private void store(PersistentDataContainer data, NamespacedKey key, Binding binding, String identity) {
        if (binding == null) data.remove(key);
        else data.set(key, STRING, binding.encode(identity));
    }

    // A copied sign item or a replacement block has no matching server-side chunk entry.
    private void write(Block block, Sign sign, Side side, Binding binding) {
        String identity = block.getType().name();
        if (sign != null) {
            identity = UUID.randomUUID().toString();
            if (binding == null) sign.getPersistentDataContainer().remove(stamp(side));
            else sign.getPersistentDataContainer().set(stamp(side), STRING, identity);
            if (!sign.update(false, false)) throw new IllegalArgumentException("Sign changed. Try again.");
        }
        store(block.getChunk().getPersistentDataContainer(), key(block, side), binding, identity);
    }

    boolean changing(SignChangeEvent event, Sign sign) {
        Side side = event.getSide();
        String name = InteractiveCommand.header(event.getLine(0));
        Player player = event.getPlayer();
        try {
            if (managed(sign, side)) throw new IllegalArgumentException("Use /icmd unbind before editing this sign face.");
            if (name == null) return false;
            var command = commands.find(name);
            if (command == null || !command.published() || !(player.hasPermission("allium.interactivesign")
                    || player.hasPermission("allium.interactivesign." + name))) {
                throw new IllegalArgumentException("You cannot create this interactive sign.");
            }
            if (SignService.waxed(sign) || SignService.hasActionSign(plugin, sign, side)) {
                throw new IllegalArgumentException("This sign face is locked.");
            }
            Block block = event.getBlock();
            checkBlock(player, block, event);
            List<String> args = InteractiveCommand.arguments(argument(event, 1), argument(event, 2), argument(event, 3));
            var next = new Binding(command, args, true);
            if (command.lines().stream().anyMatch(line -> !line.isEmpty())) {
                for (int i = 0; i < 4; i++) {
                    event.setLine(i, TextFormatter.toLegacy(InteractiveCommand.substitute(command.lines().get(i), args)));
                }
                if (SignService.header(event.getLine(0)) != null) throw new IllegalArgumentException("Choose a different display header.");
            }
            String[] expected = event.getLines().clone();
            int x = block.getX() >> 4, z = block.getZ() >> 4;
            var world = block.getWorld();
            Runnable commit = () -> {
                if (event.isCancelled() || commands.find(name) != command || !world.isChunkLoaded(x, z)
                        || !(block.getState() instanceof Sign current) || SignService.waxed(current)
                        || SignService.hasActionSign(plugin, current, side) || DynamicSigns.managed(plugin, current, side)
                        || !Arrays.equals(expected, current.getSide(side).getLines())) return;
                write(block, current, side, next);
            };
            if (BukkitServerThread.isFolia()) {
                plugin.getScheduler().runOn(BukkitServerThread.region(plugin, world, x, z), commit, () -> {}, TaskScheduler.MILLIS_PER_TICK);
            } else plugin.getScheduler().runOnServerLater(commit, TaskScheduler.MILLIS_PER_TICK);
        } catch (IllegalArgumentException invalid) {
            event.setCancelled(true);
            player.sendMessage("§c" + invalid.getMessage());
        }
        return true;
    }

    private static String argument(SignChangeEvent event, int index) {
        return Objects.toString(SignService.plain(event.getLine(index)), "");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void click(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (commands.empty() || block == null || event.getAction() != Action.RIGHT_CLICK_BLOCK
                || event.useInteractedBlock() == Event.Result.DENY) return;
        Player player = event.getPlayer();
        Sign sign = block.getType().name().endsWith("_SIGN") && block.getState() instanceof Sign face ? face : null;
        Side side = sign == null ? null : SignService.facing(sign, player.getEyeLocation());
        var binding = binding(block, sign, side);
        if (binding == null) return;
        event.setCancelled(true);
        if (event.getHand() == EquipmentSlot.HAND) {
            int line = sign != null && binding.command.hasLineActions() ? SignLineHit.line(event) : 0;
            commands.click(player, binding.command, binding.args, line);
        }
    }

    // Armor stands handle the precise hit packet before the usual entity interaction.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void clickAt(PlayerInteractAtEntityEvent event) {
        if (event.getRightClicked() instanceof ArmorStand) click(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void click(PlayerInteractEntityEvent event) {
        if (commands.empty()) return;
        var entity = event.getRightClicked();
        var binding = Binding.read(entity.getPersistentDataContainer().get(entityKey, STRING),
                entity.getUniqueId().toString(), commands::find);
        if (binding == null) return;
        event.setCancelled(true);
        var protection = plugin.getProtectionService();
        if (event.getHand() == EquipmentSlot.HAND && (protection == null ||
                protection.checkEntityInteraction(event.getPlayer(), entity, "ic", event).allowed())) {
            commands.click(event.getPlayer(), binding.command, binding.args, 0);
        }
    }

    private void clear(Block block) {
        var data = block.getChunk().getPersistentDataContainer();
        if (data.isEmpty()) return;
        data.remove(key(block, null));
        data.remove(key(block, Side.FRONT));
        data.remove(key(block, Side.BACK));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void broken(BlockBreakEvent event) { clear(event.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void placed(BlockPlaceEvent event) { clear(event.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void blownUp(BlockExplodeEvent event) { event.blockList().forEach(this::clear); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void exploded(EntityExplodeEvent event) { event.blockList().forEach(this::clear); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void push(BlockPistonExtendEvent event) {
        for (Block block : event.getBlocks()) { clear(block); clear(block.getRelative(event.getDirection())); }
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void pull(BlockPistonRetractEvent event) {
        for (Block block : event.getBlocks()) { clear(block); clear(block.getRelative(event.getDirection())); }
    }
}
