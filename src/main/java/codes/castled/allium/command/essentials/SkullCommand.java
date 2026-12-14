package codes.castled.allium.command.essentials;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.item.library.ItemBuildException;
import codes.castled.allium.item.library.SkullProfiles;
import codes.castled.allium.message.Messages;
import codes.castled.allium.scheduler.BukkitServerThread;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

public final class SkullCommand implements SpecCommandHandler {

    private static final String SPAWN = "allium.skull.spawn";
    private static final String MODIFY = "allium.skull.modify";

    private record HeldHead(int slot, ItemStack original) {}

    private final PluginStart plugin;
    private final Supplier<SkullProfiles> skullsSupplier;
    private final Supplier<ItemStack> headFactory;

    public SkullCommand(PluginStart plugin, Supplier<SkullProfiles> skullsSupplier) {
        this(plugin, skullsSupplier, () -> new ItemStack(Material.PLAYER_HEAD));
    }

    SkullCommand(PluginStart plugin, Supplier<SkullProfiles> skullsSupplier, Supplier<ItemStack> headFactory) {
        this.plugin = plugin;
        this.skullsSupplier = skullsSupplier;
        this.headFactory = headFactory;
    }

    @Override
    public CommandSpec spec() {
        return CoreCommandSpecs.SKULL;
    }

    @Override
    public void execute(BukkitCommandContext context) {
        String[] args = context.args();
        if (args.length > 2) {
            context.sendInvalidArgs(spec().selfUsage());
            return;
        }

        String ownerName;
        Player target;
        if (args.length == 0) {
            if (!(context.sender() instanceof Player self)) {
                context.sendInvalidArgs(spec().consoleUsage());
                return;
            }
            target = self;
            ownerName = self.getName();
        } else if (args.length == 1) {
            if (!(context.sender() instanceof Player self)) {
                context.sendInvalidArgs(spec().consoleUsage());
                return;
            }
            target = self;
            ownerName = args[0];
        } else {
            ownerName = args[0];
            target = context.resolveSelfOrTarget(1);
            if (target == null) {
                return;
            }
        }

        if (!UtilitySupport.guardInventoryNotBusy(plugin, context.sender(), target)) {
            return;
        }

        HeldHead held = null;
        if (target == context.sender()) {
            var inventory = target.getInventory();
            ItemStack item = inventory.getItemInMainHand();
            if (item != null && item.getType() == Material.PLAYER_HEAD && item.getItemMeta() instanceof SkullMeta meta) {
                if (!mayModify(context, meta)) return;
                held = new HeldHead(inventory.getHeldItemSlot(), item.clone());
            }
        }
        if (held == null && !maySpawn(context)) return;
        HeldHead edit = held;

        SkullProfiles skulls = skullsSupplier.get();
        if (skulls == null) {
            UtilitySupport.send(plugin, context.sender(), Messages.UTILITY_SKULL_INVALID, "{owner}", ownerName);
            return;
        }

        CompletableFuture<SkullProfiles.Resolved> future;
        try {
            future = skulls.resolve(ownerName);
        } catch (ItemBuildException invalid) {
            UtilitySupport.send(plugin, context.sender(), Messages.UTILITY_SKULL_INVALID, "{owner}", ownerName);
            return;
        }

        if (future.isDone()) {
            scheduleDelivery(context, target, ownerName, edit, future.join());
            return;
        }

        UtilitySupport.send(plugin, context.sender(), Messages.UTILITY_SKULL_PENDING, "{owner}", ownerName);
        future.whenComplete((resolved, error) -> {
            if (BukkitServerThread.isFolia()) {
                scheduleDelivery(context, target, ownerName, edit, resolved);
                return;
            }
            Runnable finish = () -> deliverOnTarget(context, target, ownerName, edit, resolved);
            if (plugin.getScheduler() != null) {
                plugin.getScheduler().runOnServer(finish);
            } else {
                finish.run();
            }
        });
    }

    private void scheduleDelivery(BukkitCommandContext context, Player target, String ownerName,
                                  @Nullable HeldHead held, SkullProfiles.Resolved resolved) {
        String targetName = target.getName();
        UtilitySupport.onTarget(plugin, context.sender(), target,
                () -> deliverOnTarget(context, target, ownerName, held, resolved),
                () -> UtilitySupport.send(plugin, context.sender(), Messages.PLAYER_NOT_FOUND, "{player}", targetName));
    }

    private void deliverOnTarget(BukkitCommandContext context, Player target, String ownerName,
                                 @Nullable HeldHead held, SkullProfiles.Resolved resolved) {
        if (!target.isOnline()) {
            UtilitySupport.send(plugin, context.sender(), Messages.PLAYER_NOT_FOUND, "{player}", target.getName());
            return;
        }
        if (!UtilitySupport.guardInventoryNotBusy(plugin, context.sender(), target)) {
            return;
        }
        if (resolved == null) {
            UtilitySupport.send(plugin, context.sender(), Messages.UTILITY_SKULL_INVALID, "{owner}", ownerName);
            return;
        }
        if (held != null) {
            if (!modify(context, target, ownerName, held, resolved)) return;
        } else {
            deliver(context, target, ownerName, resolved);
        }
        if (resolved.degraded() && resolved.warning() != null) {
            UtilitySupport.send(plugin, context.sender(), Messages.UTILITY_SKULL_DEGRADED,
                    "{owner}", ownerName, "{reason}", resolved.warning());
        }
    }

    private boolean maySpawn(BukkitCommandContext context) {
        if (context.sender().hasPermission(SPAWN)) return true;
        UtilitySupport.send(plugin, context.sender(), Messages.UTILITY_SKULL_SPAWN_DENIED);
        return false;
    }

    private boolean mayModify(BukkitCommandContext context, SkullMeta meta) {
        if (context.sender().hasPermission(MODIFY) || !meta.hasOwner() && meta.getOwnerProfile() == null) return true;
        UtilitySupport.send(plugin, context.sender(), Messages.UTILITY_SKULL_MODIFY_DENIED);
        return false;
    }

    private boolean modify(BukkitCommandContext context, Player target, String ownerName,
                           HeldHead held, SkullProfiles.Resolved resolved) {
        var inventory = target.getInventory();
        ItemStack current = inventory.getItemInMainHand();
        if (inventory.getHeldItemSlot() != held.slot() || !held.original().equals(current)
                || !(current.getItemMeta() instanceof SkullMeta meta)) {
            UtilitySupport.send(plugin, context.sender(), Messages.UTILITY_SKULL_HAND_CHANGED);
            return false;
        }
        if (!mayModify(context, meta)) return false;
        meta.setOwnerProfile(resolved.profile());
        if (!current.setItemMeta(meta)) {
            UtilitySupport.send(plugin, context.sender(), Messages.UTILITY_SKULL_INVALID, "{owner}", ownerName);
            return false;
        }
        inventory.setItemInMainHand(current);
        UtilitySupport.send(plugin, context.sender(), Messages.UTILITY_SKULL_CHANGED, "{owner}", ownerName);
        return true;
    }

    private void deliver(BukkitCommandContext context, Player target, String ownerName, SkullProfiles.Resolved resolved) {
        ItemStack head = headFactory.get();
        if (head.getItemMeta() instanceof SkullMeta meta) {
            meta.setOwnerProfile(resolved.profile());
            head.setItemMeta(meta);
        }
        Map<Integer, ItemStack> leftover = target.getInventory().addItem(head);
        if (leftover != null && !leftover.isEmpty() && target.getWorld() != null) {
            for (ItemStack drop : leftover.values()) {
                if (!UtilitySupport.isAir(drop)) {
                    target.getWorld().dropItemNaturally(target.getLocation(), drop);
                }
            }
        }
        UtilitySupport.send(plugin, context.sender(), Messages.UTILITY_SKULL_GIVEN,
                "{owner}", ownerName,
                "{player}", target.getName());
        if (target != context.sender()) {
            UtilitySupport.send(plugin, target, Messages.UTILITY_SKULL_GIVEN,
                    "{owner}", ownerName,
                    "{player}", target.getName());
            UtilitySupport.audit(plugin, context.sender(), "skull",
                    "owner=" + ownerName + " target=" + target.getName() + " degraded=" + resolved.degraded());
        }
    }
}
