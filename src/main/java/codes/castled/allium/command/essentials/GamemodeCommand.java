package codes.castled.allium.command.essentials;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.Messages;
import codes.castled.allium.naming.NameCache;
import codes.castled.allium.naming.PlayerNameVisibility;
import codes.castled.allium.player.PendingGamemodes;
import codes.castled.allium.portable.SilentActions;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import org.bukkit.GameMode;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class GamemodeCommand implements SpecCommandHandler.Immediate {

    private final PluginStart plugin;
    private final @Nullable PendingGamemodes pending;
    // A later command supersedes a lookup or region dispatch still waiting for the same name.
    private final Map<String, Object> requests = new ConcurrentHashMap<>();

    public GamemodeCommand(PluginStart plugin) {
        this(plugin, null);
    }

    public GamemodeCommand(PluginStart plugin, @Nullable PendingGamemodes pending) {
        this.plugin = plugin;
        this.pending = pending;
    }

    @Override
    public CommandSpec spec() {
        return CoreCommandSpecs.GAMEMODE;
    }

    @Override
    public AliasTransform transformExecutionArgs(String label, String[] args) {
        String fixedMode = CoreCommandSpecs.gamemodeAlias(label);
        if (fixedMode == null) {
            return new AliasTransform.Pass(args);
        }
        // The renderer checks -s permission and strips the flag after alias expansion.
        int arguments = SilentActions.strip(args).args().length;
        if ("toggle".equals(fixedMode)) {
            if (arguments != 0) {
                return new AliasTransform.InvalidUsage(java.util.List.of(
                        codes.castled.allium.command.spec.CommandUsage.of("", "Cycles your gamemode")));
            }
            return new AliasTransform.Pass(SpecCommandHandler.prepend(fixedMode, args));
        }
        if (arguments > 1) {
            String mode = UtilitySupport.titleCase(fixedMode);
            return new AliasTransform.InvalidUsage(java.util.List.of(
                    codes.castled.allium.command.spec.CommandUsage.of("", "Switches you to " + mode),
                    codes.castled.allium.command.spec.CommandUsage.of("<player>", "Switches another player to " + mode,
                            spec().othersPermission())));
        }
        return new AliasTransform.Pass(SpecCommandHandler.prepend(fixedMode, args));
    }

    @Override
    public AliasTransform transformCompletionArgs(String label, String[] args) {
        String fixedMode = CoreCommandSpecs.gamemodeAlias(label);
        if (fixedMode == null) return new AliasTransform.Pass(args);
        if ("toggle".equals(fixedMode)) return AliasTransform.NoCompletion.INSTANCE;
        return new AliasTransform.Pass(SpecCommandHandler.prepend(fixedMode, args));
    }

    @Override
    public boolean executeWithResult(BukkitCommandContext context) {
        String[] args = context.args();
        if (args.length == 0 || args.length > 2) {
            context.sendInvalidArgs(spec().selfUsage());
            return false;
        }

        GameMode mode;
        if (args[0].equalsIgnoreCase("toggle") && args.length == 1 && context.sender() instanceof Player player) {
            mode = switch (player.getGameMode()) {
                case SURVIVAL -> GameMode.CREATIVE;
                case CREATIVE -> GameMode.ADVENTURE;
                default -> GameMode.SURVIVAL;
            };
        } else {
            mode = parseGamemode(args[0]);
        }
        if (mode == null) {
            context.sendInvalidArgs(spec().selfUsage());
            return false;
        }

        // Shown as "Survival", like every other mode and item name in messages.
        String modeName = UtilitySupport.titleCase(mode.name());
        // Each mode has its own node (legacy Allium): /gamemode alone grants none of them.
        if (!context.sender().hasPermission(modePermission(mode))) {
            plugin.getMessageManager().send(context.sender(), Messages.GAMEMODE_MODE_DENIED, "{mode}", modeName);
            return false;
        }

        if (args.length == 1) {
            Player self = context.resolveSelfOrTarget(1);
            return self != null && applyOnline(context, self, mode);
        }
        CommandSender sender = context.sender();
        if (!sender.hasPermission(spec().othersPermission())) {
            denied(sender);
            return false;
        }
        String name = args[1];
        // A partial online match must never win over the exact name of an offline player.
        Player target = plugin.getServer().getPlayerExact(name);
        if (target != null) return applyOnline(context, target, mode);
        if (!sender.hasPermission("allium.gamemode.offline") || !NameCache.isValidName(name)) {
            notFound(sender, name);
            return false;
        }
        if (pending == null || plugin.getPlayerNames() == null) {
            failed(sender, name);
            return false;
        }
        resolveOffline(context, name, mode);
        // An asynchronous assignment cannot confirm an immediate effect for a paid sign.
        return false;
    }

    private boolean applyOnline(BukkitCommandContext context, Player target, GameMode mode) {
        if (!PlayerNameVisibility.canSeeTarget(context.sender(), target)) {
            notFound(context.sender(), target.getName());
            return false;
        }
        String name = target.getName();
        String key = name.toLowerCase(Locale.ROOT);
        var id = target.getUniqueId();
        Object ticket = new Object();
        requests.put(key, ticket);
        String modeName = UtilitySupport.titleCase(mode.name());
        boolean[] applied = {true};
        UtilitySupport.onTarget(plugin, context.sender(), target, () -> {
            if (!requests.remove(key, ticket)) return;
            target.setGameMode(mode);
            if (target.getGameMode() != mode) {
                applied[0] = false;
                return;
            }
            if (pending != null) pending.clear(id);
            if (target != context.sender()) {
                context.sendOutcome(context.sender(), "other", "{player}", target.getName(), "{mode}", modeName);
            }
            context.notifyTarget(target, "self", "{mode}", modeName);
        }, () -> {
            // The player's Folia scheduler retired between lookup and execution. Use the exact
            // identity we already checked, and never redirect that action to a new connection.
            if (!requests.remove(key, ticket) || !connected(context.sender())) return;
            if (target != context.sender() && pending != null && canQueue(context, mode)) {
                queue(context, new NameCache.Entry(id, name, System.currentTimeMillis()), mode, false);
            } else {
                notFound(context.sender(), name);
            }
        });
        return applied[0];
    }

    private void resolveOffline(BukkitCommandContext context, String name, GameMode mode) {
        CommandSender sender = context.sender();
        String key = name.toLowerCase(Locale.ROOT);
        Object ticket = new Object();
        requests.put(key, ticket);
        Runnable retired = () -> requests.remove(key, ticket);
        plugin.getPlayerNames().resolve(name).whenComplete((found, error) -> {
            TaskHandle handle = BukkitServerThread.runFor(plugin, plugin.getScheduler(), sender, () -> {
                if (!requests.remove(key, ticket) || !connected(sender)) return;
                if (error != null) {
                    failed(sender, name);
                } else if (found.isEmpty()) {
                    notFound(sender, name);
                } else if (!canQueue(context, mode)) {
                    denied(sender);
                } else {
                    queue(context, found.get(), mode, true);
                }
            }, retired, 0L);
            if (handle == TaskHandle.NONE) retired.run();
        });
    }

    private boolean canQueue(BukkitCommandContext context, GameMode mode) {
        CommandSender sender = context.sender();
        return sender.hasPermission(spec().basePermission()) && sender.hasPermission(spec().othersPermission())
                && sender.hasPermission("allium.gamemode.offline") && sender.hasPermission(modePermission(mode))
                && (!context.silent() || sender.hasPermission(SilentActions.PERMISSION));
    }

    private void queue(BukkitCommandContext context, NameCache.Entry entry, GameMode mode, boolean allowJoined) {
        CommandSender sender = context.sender();
        String staff = sender instanceof Player ? sender.getName() : "Console";
        var saved = pending.queueIfOffline(entry.uuid(), entry.name(), mode, staff, context.silent());
        if (saved == null) {
            // They logged in while storage was resolving the name. Refuse renamed/reused names.
            Player live = plugin.getServer().getPlayerExact(entry.name());
            if (!allowJoined || live == null || !entry.uuid().equals(live.getUniqueId())) notFound(sender, entry.name());
            else applyOnline(context, live, mode);
            return;
        }
        saved.whenComplete((ignored, failure) -> BukkitServerThread.runFor(plugin, plugin.getScheduler(), sender, () -> {
            if (!connected(sender)) return;
            if (failure != null) failed(sender, entry.name());
            else plugin.getMessageManager().send(sender, Messages.GAMEMODE_QUEUED, "{player}", entry.name(),
                    "{mode}", UtilitySupport.titleCase(mode.name()));
        }, () -> {}, 0L));
    }

    private boolean connected(CommandSender sender) {
        return !(sender instanceof Player player) || player.isOnline() && plugin.getServer().getPlayer(player.getUniqueId()) == player;
    }

    private void denied(CommandSender sender) {
        plugin.getMessageManager().sendByKey(sender, spec().messageKeys().noPermissionKey(), "{cmd}", "gamemode for others");
    }

    private void notFound(CommandSender sender, String name) {
        plugin.getMessageManager().sendByKey(sender, spec().messageKeys().playerNotFoundKey(), "{player}", name);
    }

    private void failed(CommandSender sender, String name) {
        plugin.getMessageManager().send(sender, Messages.GAMEMODE_QUEUE_FAILED, "{player}", name);
    }

    /** {@code allium.gamemode.<mode>}, required to switch anyone (yourself or, with .others, another player) to that mode. */
    public static String modePermission(GameMode mode) {
        return "allium.gamemode." + mode.name().toLowerCase(Locale.ROOT);
    }

    @Nullable
    public static GameMode parseGamemode(String input) {
        if (input == null) {
            return null;
        }
        return switch (input.toLowerCase(Locale.ROOT)) {
            case "0", "s", "survival" -> GameMode.SURVIVAL;
            case "1", "c", "creative" -> GameMode.CREATIVE;
            case "2", "a", "adventure" -> GameMode.ADVENTURE;
            case "3", "sp", "spectator" -> GameMode.SPECTATOR;
            default -> null;
        };
    }
}
