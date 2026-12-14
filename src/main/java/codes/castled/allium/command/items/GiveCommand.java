package codes.castled.allium.command.items;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.item.ProviderKey;
import codes.castled.allium.item.ResolutionStatus;
import codes.castled.allium.item.delivery.DeliveryOutcome;
import codes.castled.allium.item.delivery.ItemDeliveryService;
import codes.castled.allium.item.delivery.OverflowPolicy;
import codes.castled.allium.item.library.ItemBuildException;
import codes.castled.allium.item.library.ItemLibrary;
import codes.castled.allium.item.spec.GiveItemPolicy;
import codes.castled.allium.item.spec.GiveSpec;
import codes.castled.allium.item.spec.ItemAliases.ResolvedItem;
import codes.castled.allium.item.spec.ItemReference;
import codes.castled.allium.item.spec.ItemSpecException;
import codes.castled.allium.item.spec.ItemSpecParser;
import codes.castled.allium.scheduler.BukkitServerThread;
import org.bukkit.command.CommandSender;
import org.bukkit.inventory.ItemStack;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * {@code /give <player> <item[,item...]> [amount] [key:value...] [-e] [--overflow=...]}: the M1
 * harness for the item library. Each target gets its own freshly built items, so signed items
 * are never shared between players.
 */
public final class GiveCommand implements SpecCommandHandler {

    public static final String PERMISSION_PRIVILEGED = "allium.give.privileged";
    /** Vanilla's selector permission (permission level 2); Paper's {@code players()} argument enforces it too. */
    public static final String PERMISSION_SELECTOR = "minecraft.command.selector";

    private final PluginStart plugin;
    private final Supplier<ItemSpecParser> parser;
    private final ItemLibrary library;
    private final ItemDeliveryService delivery;
    private final Supplier<OverflowPolicy> defaultPolicy;
    private final Supplier<GiveItemPolicy> itemPolicy;

    public GiveCommand(PluginStart plugin, Supplier<ItemSpecParser> parser, ItemLibrary library,
                       ItemDeliveryService delivery, Supplier<OverflowPolicy> defaultPolicy) {
        this(plugin, parser, library, delivery, defaultPolicy, GiveItemPolicy::allowAll);
    }

    public GiveCommand(PluginStart plugin, Supplier<ItemSpecParser> parser, ItemLibrary library,
                       ItemDeliveryService delivery, Supplier<OverflowPolicy> defaultPolicy,
                       Supplier<GiveItemPolicy> itemPolicy) {
        this.plugin = plugin;
        this.parser = parser;
        this.library = library;
        this.delivery = delivery;
        this.defaultPolicy = defaultPolicy;
        this.itemPolicy = itemPolicy != null ? itemPolicy : GiveItemPolicy::allowAll;
    }

    public List<String> completeItems(String prefix){
        if(plugin.getModuleManager().getModule("items") instanceof codes.castled.allium.module.ItemsModule module)return module.complete(prefix);
        return List.of();
    }
    @Override
    public CommandSpec spec() {
        return CoreCommandSpecs.GIVE;
    }

    /** Shared runtime admission check used by both Bukkit and Paper Brigadier adapters. */
    public codes.castled.allium.command.spec.CommandFamilyPolicy.Admission admission(CommandSender sender, String label) {
        var cm = plugin.getCommandManager();
        if (cm == null) {
            String perm = spec().basePermission();
            return perm == null || perm.isEmpty() || sender.hasPermission(perm)
                    ? codes.castled.allium.command.spec.CommandFamilyPolicy.Admission.ALLOWED
                    : codes.castled.allium.command.spec.CommandFamilyPolicy.Admission.NO_PERMISSION;
        }
        return cm.getFamilyPolicy().admission(spec(), label, sender::hasPermission);
    }

    /** Also used by Paper's native command adapter, which resolves vanilla selectors itself. */
    public boolean canUse(CommandSender sender) {
        return admission(sender, spec().canonicalName())
                == codes.castled.allium.command.spec.CommandFamilyPolicy.Admission.ALLOWED;
    }

    /**
     * Enforces runtime command-family policy and permission before Paper Brigadier executes
     * {@code /give}, sending the same disabled/no-permission feedback as the Bukkit renderer.
     */
    public boolean admitExecution(CommandSender sender, String label) {
        var decision = admission(sender, label);
        if (decision == codes.castled.allium.command.spec.CommandFamilyPolicy.Admission.ALLOWED) {
            return true;
        }
        if (plugin.getMessageManager() != null) {
            if (decision == codes.castled.allium.command.spec.CommandFamilyPolicy.Admission.DISABLED) {
                plugin.getMessageManager().sendByKey(sender, spec().messageKeys().moduleDisabledKey());
            } else {
                plugin.getMessageManager().sendByKey(sender, spec().messageKeys().noPermissionKey(), "{cmd}", spec().canonicalName());
            }
        }
        return false;
    }

    @Override
    public void execute(BukkitCommandContext context) {
        String[] args = context.args();
        if (args.length < 2) {
            context.sendInvalidArgs(spec().selfUsage());
            return;
        }
        List<Player> targets = targets(context, args[0]);
        if (targets.isEmpty()) {
            return;
        }
        give(context.sender(), targets, String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
    }

    /**
     * Gives {@code specText} ({@code <item[,item...]> [amount] [key:value...] [flags]}) to each
     * target. Shared by the Bukkit command and Paper's Brigadier registration, which resolves
     * targets from the full execution context.
     */
    public void give(CommandSender sender, List<Player> targets, String specText) {
        if (!admitExecution(sender, spec().canonicalName())) {
            return;
        }
        GiveSpec spec;
        List<ResolvedItem> expanded;
        try {
            spec = parser.get().parse(specText);
            expanded = library.expand(spec);
        } catch (ItemSpecException e) {
            send(sender, "invalid", "{reason}", e.getMessage());
            return;
        }
        OverflowPolicy policy = defaultPolicy.get();
        if (spec.overflow().isPresent()) {
            policy = OverflowPolicy.fromConfig(spec.overflow().get()).orElse(null);
            if (policy == null) {
                send(sender, "invalid", "{reason}", "--overflow must be drop, refuse or partial");
                return;
            }
        }
        GiveItemPolicy giveItemPolicy = itemPolicy.get();
        var itemService = plugin.getItemService();
        for (ResolvedItem item : expanded) {
            ProviderKey canonical = item.reference().key();
            ProviderKey publicKey = itemService == null ? canonical : itemService.publicItemKey(canonical);
            if (itemService != null && itemService.hiddenFromGive(canonical)) {
                send(sender, "policy-denied", "{item}", canonical.asString(), "{reason}", "internal display model");
                return;
            }
            if (giveItemPolicy != null && !giveItemPolicy.isDefaultPermissive()) {
                boolean bypassPolicy = !(sender instanceof Player) || sender.hasPermission(GiveItemPolicy.PERMISSION_BYPASS);
                GiveItemPolicy.Decision decision = giveItemPolicy.evaluate(canonical, publicKey, bypassPolicy, sender::hasPermission);
                if (!decision.allowed()) {
                    send(sender, "policy-denied", "{item}", canonical.asString(), "{reason}", decision.reason());
                    return;
                }
            }
        }
        String itemText = spec.items().stream().map(ItemReference::text).collect(Collectors.joining(","));
        warnDisabledTools(sender, expanded);
        boolean mayGivePrivileged = sender.hasPermission(PERMISSION_PRIVILEGED);
        for (Player target : targets) {
            ItemLibrary.Prepared prepared;
            try {
                prepared = library.buildForGive(expanded, mayGivePrivileged,
                        plugin.getConfig().getBoolean("allow-unsafe-enchants", false) && sender.hasPermission("allium.enchant.unsafe"));
            } catch (ItemBuildException.Privileged e) {
                send(sender, "privileged", "{item}", itemText, "{behavior}", e.behavior(), "{permission}", PERMISSION_PRIVILEGED);
                return;
            } catch (ItemBuildException.Unresolved e) {
                send(sender, "unresolved", "{item}", itemText, "{status}", describe(e.status()), "{reason}", e.getMessage());
                return;
            } catch (ItemBuildException e) {
                if(codes.castled.allium.item.library.EnchantFeedback.send(plugin,sender,e.getMessage()))return;
                send(sender, "failed", "{item}", itemText, "{reason}", e.getMessage());
                return;
            }
            if (prepared.async()) {
                send(sender, "pending", "{player}", target.getName());
            }
            String targetName = target.getName();
            String displayNames = prepared.items().stream()
                    .map(item -> displayName(item.stack()))
                    .distinct()
                    .collect(Collectors.joining(", "));
            OverflowPolicy chosen = policy;
            delivery.deliver(sender, target, prepared, spec.equip(), chosen)
                    .whenComplete((outcome, error) -> report(sender, target, targetName, displayNames, chosen, outcome, error));
        }
    }

    /**
     * Giving the item of a tool whose definition is disabled works, but the item then acts as its
     * plain carrier (the Lazy Axe ships disabled): say so, rather than leave the giver guessing.
     */
    private void warnDisabledTools(CommandSender sender, List<ResolvedItem> items) {
        if (!(plugin.getModuleManager().getModule("tools") instanceof codes.castled.allium.module.ToolsModule tools)) {
            return;
        }
        for (ResolvedItem item : items) {
            tools.disabledDefinitionFor(item.reference().key()).ifPresent(definition -> send(sender, "warning", "{warning}",
                    definition.name() + " is disabled (" + definition.file() + ": enabled: false), so it works as a plain "
                            + "item until you set enabled: true and restart."));
        }
    }

    /** A target selector or name that resolved to no player (vanilla's own message text). */
    public void reportTargetError(CommandSender sender, String message) {
        send(sender, "no-target", "{reason}", message);
    }

    private void send(CommandSender recipient, String outcome, String... replacements) {
        String key = spec().messageKeys().outcomeKey(outcome);
        if (key != null) {
            plugin.getMessageManager().sendByKey(recipient, key, replacements);
        }
    }

    private String displayName(ItemStack item) {
        var meta = item.getItemMeta();
        if (meta != null && meta.hasDisplayName() && org.bukkit.ChatColor.stripColor(meta.getDisplayName()).isBlank()) {
            // Framed items may put their visible title inside the tooltip lore.
            var items = plugin.getItemService();
            if (items != null) {
                return items.identify(item).map(ref -> ref.appearance())
                        .filter(key -> key.provider().equals(ProviderKey.ALLIUM))
                        .flatMap(key -> items.getAlliumItem(key.id()))
                        .map(definition -> definition.displayName())
                        .map(name -> org.bukkit.ChatColor.stripColor(org.bukkit.ChatColor.translateAlternateColorCodes('&', name)))
                        .filter(name -> !name.isBlank())
                        .orElseGet(() -> UtilitySupport.itemName(item));
            }
        }
        return UtilitySupport.itemName(item);
    }

    private void report(CommandSender sender, Player target, String targetName, String item, OverflowPolicy policy,
                        DeliveryOutcome outcome, Throwable error) {
        if (error != null) {
            plugin.logger().warning("Give to " + targetName + " failed: " + error);
            onOwner(sender, () -> send(sender, "failed", "{item}", item, "{reason}", String.valueOf(error.getMessage())));
            return;
        }
        String[] values = {"{player}", targetName, "{item}", item, "{amount}", Integer.toString(outcome.requested()),
                "{given}", Integer.toString(outcome.given()), "{dropped}", Integer.toString(outcome.dropped()),
                "{leftover}", Integer.toString(outcome.leftover()), "{policy}", policy.configName()};
        if ((outcome.status() == DeliveryOutcome.Status.DELIVERED || outcome.status() == DeliveryOutcome.Status.DEGRADED)
                && target != sender) {
            onOwner(target, () -> {
                if (target.isOnline()) send(target, "received", values);
            });
        }
        onOwner(sender, () -> {
            switch (outcome.status()) {
                case DELIVERED -> send(sender, outcome.dropped() > 0 ? "dropped" : "delivered", values);
                case DEGRADED -> send(sender, "degraded", values);
                case PARTIAL -> send(sender, "partial", values);
                case REFUSED_FULL -> send(sender, "refused", values);
                case REFUSED_UNRESOLVED -> send(sender, "refused-unresolved", values);
                case TARGET_OFFLINE -> send(sender, "offline", values);
                case CANCELLED_BY_EVENT -> send(sender, "cancelled", values);
                case FAILED -> send(sender, "failed", "{item}", item, "{reason}", "delivery failed");
            }
            for (String warning : outcome.warnings()) {
                if (codes.castled.allium.item.library.EnchantFeedback.send(plugin, sender, warning)) continue;
                send(sender, "warning", "{warning}", warning);
            }
        });
    }

    private void onOwner(CommandSender recipient, Runnable action) {
        if (!BukkitServerThread.isFolia()) {
            action.run();
            return;
        }
        BukkitServerThread.onOwner(plugin, plugin.getScheduler(), recipient, () -> {
            if (!(recipient instanceof Player player) || player.isOnline()) action.run();
        });
    }

    /**
     * Vanilla {@code /give} targeting: a player name, a UUID, or a selector ({@code @p}, {@code @a},
     * {@code @r}, {@code @s}, ...) resolved through the server's own selector parser from the
     * sender's context (a command block's position, {@code /execute as ... at ...}). Like vanilla,
     * a selector that matches only non-players is an error rather than an empty give, and selectors
     * need vanilla's {@code minecraft.command.selector} permission.
     */
    private List<Player> targets(BukkitCommandContext context, String raw) {
        List<Player> out = new ArrayList<>();
        if (raw.startsWith("@")) {
            if (!context.sender().hasPermission(PERMISSION_SELECTOR)) {
                context.sendOutcome(context.sender(), "invalid", "{reason}", "selectors such as " + raw + " need "
                        + PERMISSION_SELECTOR + "; name the player instead");
                return List.of();
            }
            List<Entity> matched;
            try {
                matched = plugin.getServer().selectEntities(context.sender(), raw);
            } catch (IllegalArgumentException e) {
                context.sendOutcome(context.sender(), "invalid", "{reason}", "bad selector " + raw + ": " + e.getMessage());
                return List.of();
            }
            for (Entity entity : matched) {
                if (entity instanceof Player player) {
                    out.add(player);
                }
            }
            if (out.isEmpty() && !matched.isEmpty()) {
                context.sendOutcome(context.sender(), "invalid", "{reason}", "only players may be given items (" + raw + ")");
                return List.of();
            }
        } else if (raw.length() == 36 && raw.chars().filter(c -> c == '-').count() == 4) {
            try {
                Player player = plugin.getServer().getPlayer(java.util.UUID.fromString(raw));
                if (player != null) {
                    out.add(player);
                }
            } catch (IllegalArgumentException ignored) {
                // not a UUID after all; reported as an unknown player below
            }
        } else {
            Player player = plugin.getServer().getPlayerExact(raw);
            if (player != null) {
                out.add(player);
            }
        }
        if (out.isEmpty()) {
            plugin.getMessageManager().sendByKey(context.sender(), spec().messageKeys().playerNotFoundKey(), "{player}", raw);
        }
        return out;
    }

    /** Why an item could not be found, in words: "unknown item", "its plugin is not installed", ... */
    static String describe(ResolutionStatus status) {
        return switch (status) {
            case RESOLVED -> "found";
            case UNKNOWN_ID -> "unknown item";
            case PROVIDER_ABSENT -> "its plugin is not installed";
            case PROVIDER_LOADING -> "its plugin is still loading";
            case PROVIDER_FAILED -> "its plugin failed to load";
            case REJECTED -> "refused";
        };
    }
}
