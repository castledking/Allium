package codes.castled.allium.economy;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandRenderer;
import codes.castled.allium.command.CommandMapBridge;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.message.Messages;
import codes.castled.allium.module.EconomyModule;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * Outcomes-aware cost and persistent cooldown coordinator for self-service convenience commands
 * ({@code command-policy.actions}) and for any other command ({@code command-policy.commands}).
 *
 * <p>Uses {@link PaidActionService} with {@link EconomyReservations.Kind#COMMAND} so funds are
 * reserved before mutation and captured (with cooldown persisted) strictly when the command
 * delivers its effect; refusals, no-ops, and disconnects release the hold without charging or
 * recording a cooldown.
 *
 * <p>A priced command from {@code commands} is taken over once every other listener has ruled on
 * it: Allium holds the price, runs the command itself and settles on its result. Allium's own
 * commands report whether they took effect; one that finishes later (a teleport, a kit) cannot be
 * priced here. Other plugins' commands report only whether they ran.
 */
public final class PaidCommandService implements Listener {

    private final PluginStart plugin;
    private final PaidActionService actions;
    @Nullable
    private final CommandCooldownRepository repository;
    @Nullable
    private final Executor io;
    private final LongSupplier clock;
    private final Map<UUID, Map<String, Long>> cooldowns = new ConcurrentHashMap<>();
    private final Set<UUID> loaded = ConcurrentHashMap.newKeySet();
    private volatile CommandActionPolicy policy;
    private volatile CommandCostRules commandRules = CommandCostRules.EMPTY;
    private volatile Function<String, Command> commandLookup;
    private volatile CommandMap commandMap;
    private final Set<String> warned = ConcurrentHashMap.newKeySet();
    /** Each command's canonical identity (see CommandMapBridge), so aliases Paper copies still match. */
    private final Map<Command, Object> identities = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public PaidCommandService(PluginStart plugin,
                              @Nullable CommandCooldownRepository repository,
                              @Nullable Executor io,
                              LongSupplier clock) {
        this(plugin, new PaidActionService(plugin, io), repository, io, clock, readPolicySafe(plugin));
        this.commandRules = readCommandRulesSafe(plugin);
    }

    public PaidCommandService(PluginStart plugin,
                              PaidActionService actions,
                              @Nullable CommandCooldownRepository repository,
                              @Nullable Executor io,
                              LongSupplier clock,
                              CommandActionPolicy initialPolicy) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.actions = Objects.requireNonNull(actions, "actions");
        this.repository = repository;
        this.io = io;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.policy = Objects.requireNonNull(initialPolicy, "initialPolicy");
    }

    public void enable() {
        if (plugin.getServer() != null && plugin.getServer().getPluginManager() != null) {
            plugin.getServer().getPluginManager().registerEvents(this, codes.castled.allium.PluginStart.bukkitPlugin(plugin));
            for (Player online : plugin.getServer().getOnlinePlayers()) {
                loadPlayer(online.getUniqueId());
            }
        }
    }

    public void close() {
        closed = true;
        actions.close();
        HandlerList.unregisterAll(this);
        cooldowns.clear();
        loaded.clear();
    }

    public boolean busy(@Nullable Player player) {
        return actions.busy(player);
    }

    public CommandActionPolicy policy() {
        return policy;
    }

    public CommandCostRules commandRules() {
        return commandRules;
    }

    public codes.castled.allium.config.ReloadCoordinator.Prepared prepareReload(ConfigurationSection candidateRoot) {
        CommandActionPolicy next = readPolicy(candidateRoot);
        CommandCostRules nextCommands = readCommandRules(candidateRoot);
        return codes.castled.allium.config.ReloadCoordinator.Prepared.of(() -> {
            policy = next;
            commandRules = nextCommands;
            warned.clear();
            identities.clear();
        });
    }

    public void setPolicy(CommandActionPolicy next) {
        this.policy = Objects.requireNonNull(next, "next");
    }

    public void setCommandRules(CommandCostRules next) {
        this.commandRules = Objects.requireNonNull(next, "next");
        warned.clear();
        identities.clear();
    }

    /** Tests: how a typed label finds its command. */
    void commandLookup(Function<String, Command> lookup) {
        this.commandLookup = lookup;
    }

    /**
     * Executes an outcomes-aware convenience command for {@code player}.
     *
     * @param player   the player paying the cost / incurring the cooldown
     * @param action   canonical action key in {@link CommandActionPolicy#SUPPORTED_ACTIONS}
     * @param precheck synchronous non-mutating check run before reserving funds (must send its own refusal message when returning {@code false})
     * @param deliver  owning-thread mutation returning {@code true} iff the effect actually occurred
     */
    public void execute(Player player, String action, BooleanSupplier precheck, BooleanSupplier deliver) {
        Objects.requireNonNull(player, "player");
        String key = CommandActionPolicy.normalizeKey(action);
        CommandActionPolicy.Rule rule = policy.ruleFor(key);
        boolean charge = rule.cost().minor() > 0 && !bypassesCost(player, key);
        boolean enforceCooldown = rule.cooldownMillis() > 0 && !bypassesCooldown(player, key);

        if (!charge && !enforceCooldown) {
            deliver.getAsBoolean();
            return;
        }
        perform(player, key, "/" + key, rule, charge, enforceCooldown, precheck, () -> true,
                (stillValid, done) -> done.accept(deliver.getAsBoolean()));
    }

    /** Runs a delivery that reports its result once, possibly later. */
    @FunctionalInterface
    private interface Run {
        void run(BooleanSupplier stillValid, Consumer<Boolean> done);
    }

    /**
     * The shared flow: refuse during a cooldown, run the precheck, then either deliver (no price)
     * or hold the price, deliver and settle. The cooldown starts only when delivery succeeds.
     */
    private void perform(Player player, String cooldownKey, String display, CommandActionPolicy.Rule rule,
                         boolean charge, boolean enforceCooldown, BooleanSupplier precheck,
                         BooleanSupplier stillApplies, Run deliver) {
        if (enforceCooldown) {
            if (repository != null && !loaded.contains(player.getUniqueId())) {
                UtilitySupport.send(plugin, player, Messages.COMMAND_POLICY_LOADING);
                return;
            }
            long remaining = remainingCooldownMillis(player.getUniqueId(), cooldownKey);
            if (remaining > 0L) {
                UtilitySupport.send(plugin, player, Messages.COMMAND_POLICY_COOLDOWN,
                        "{command}", display, "{time}", formatDuration(remaining));
                return;
            }
        }
        if (!precheck.getAsBoolean()) {
            return;
        }
        if (!charge) {
            deliver.run(() -> player.isOnline() && stillApplies.getAsBoolean(), ok -> {
                if (Boolean.TRUE.equals(ok)) {
                    recordCooldown(player.getUniqueId(), cooldownKey, rule.cooldownMillis());
                }
            });
            return;
        }

        UUID workflowId = UUID.randomUUID();
        String fingerprint = EconomyReservations.fingerprint(
                "command", cooldownKey, player.getUniqueId().toString(), Long.toString(rule.cost().minor()), workflowId.toString());
        actions.execute(new PaidActionService.LiveRequest(
                EconomyReservations.Kind.COMMAND,
                workflowId,
                player,
                rule.cost(),
                fingerprint,
                "Paid command " + display,
                () -> player.isOnline()
                        && (!enforceCooldown || remainingCooldownMillis(player.getUniqueId(), cooldownKey) == 0L)
                        && stillApplies.getAsBoolean(),
                (stillValid, complete) -> {
                    if (!stillValid.getAsBoolean()) {
                        complete.accept(PaidActionOutcome.refused("precondition changed"));
                        return;
                    }
                    deliver.run(stillValid, ok -> {
                        if (Boolean.TRUE.equals(ok)) {
                            if (enforceCooldown) {
                                recordCooldown(player.getUniqueId(), cooldownKey, rule.cooldownMillis());
                            }
                            complete.accept(PaidActionOutcome.delivered());
                        } else {
                            complete.accept(PaidActionOutcome.refused("command did not deliver"));
                        }
                    });
                },
                result -> reportResult(player, display, rule.cost(), result),
                true
        ));
    }

    /**
     * {@code command-policy.commands}: takes over a priced or cooled-down command once every other
     * listener (Hide, other plugins' blockers) has let it through, then runs it through
     * {@link #perform}. Commands without an entry, unknown commands and commands the player may
     * not use pass untouched, so the server answers them as usual.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        CommandCostRules rules = commandRules;
        if (closed || rules.isEmpty()) return;
        String line = event.getMessage();
        if (line == null || !line.startsWith("/")) return;
        String body = line.substring(1);
        String[] parts = body.split(" ");
        if (parts.length == 0 || parts[0].isEmpty()) return;
        String label = parts[0].toLowerCase(Locale.ROOT);
        String[] args = Arrays.copyOfRange(parts, 1, parts.length);
        Command command = lookup(label);
        if (command == null) return;
        Set<String> names = new LinkedHashSet<>();
        names.add(CommandCostRules.withoutNamespace(label));
        names.add(CommandCostRules.withoutNamespace(command.getName().toLowerCase(Locale.ROOT)));
        for (String alias : command.getAliases()) {
            names.add(CommandCostRules.withoutNamespace(alias.toLowerCase(Locale.ROOT)));
        }
        if (!rules.names(names) && !sameCommandAsAnEntry(rules, command, names)) return;
        List<String> words = new ArrayList<>();
        for (String arg : args) {
            if (!arg.isEmpty()) words.add(arg);
        }
        var found = rules.match(names, words.toArray(String[]::new));
        if (found.isEmpty()) return;
        CommandCostRules.Match match = found.get();

        Player player = event.getPlayer();
        BukkitCommandRenderer renderer = command instanceof PluginCommand owned
                && owned.getExecutor() instanceof BukkitCommandRenderer allium ? allium : null;
        boolean alliums = renderer != null || (command instanceof PluginIdentifiableCommand identified
                && identified.getPlugin() == PluginStart.bukkitPlugin(plugin));
        if (alliums) {
            String canonical = renderer == null ? command.getName() : renderer.spec().canonicalName();
            if (CommandActionPolicy.SUPPORTED_ACTIONS.contains(CommandActionPolicy.normalizeKey(canonical))) {
                warnOnce(match.key(), "command-policy.commands." + match.key() + ": /" + canonical
                        + " has its own entry under command-policy.actions; this one is ignored");
                return;
            }
            if (renderer == null || !renderer.confirmsOutcome()) {
                warnOnce(match.key(), "command-policy.commands." + match.key() + ": Allium's /" + canonical
                        + " does not report whether it worked (teleports, kits and menus finish later), so it"
                        + " cannot be priced here; this entry is ignored");
                return;
            }
        }
        if (!command.testPermissionSilent(player)) return;

        String permission = match.permissionSuffix();
        CommandActionPolicy.Rule rule = match.rule();
        boolean charge = rule.cost().minor() > 0 && !bypassesCost(player, permission);
        boolean enforceCooldown = rule.cooldownMillis() > 0 && !bypassesCooldown(player, permission);
        if (!charge && !enforceCooldown) return;

        event.setCancelled(true);
        BukkitCommandRenderer confirmed = renderer;
        perform(player, match.cooldownKey(), match.display(), rule, charge, enforceCooldown,
                () -> true,
                () -> command.testPermissionSilent(player),
                (stillValid, done) -> dispatch(player, command, confirmed, label, args, body, done));
    }

    /** Runs the command and reports whether it took effect. */
    private void dispatch(Player player, Command command, @Nullable BukkitCommandRenderer renderer, String label,
                          String[] args, String body, Consumer<Boolean> done) {
        try {
            if (renderer != null) {
                renderer.runConfirmed(player, label, args, done);
            } else if (command instanceof PluginCommand) {
                // Its executor's own answer: false is a usage reply.
                done.accept(command.execute(player, label, args));
            } else {
                done.accept(player.performCommand(body));
            }
        } catch (RuntimeException failure) {
            if (plugin.logger() != null) {
                plugin.logger().warning("/" + label + " failed for " + player.getName() + ": " + failure.getMessage());
            }
            player.sendMessage(ChatColor.RED + "An internal error occurred while attempting to perform this command");
            done.accept(false);
        }
    }

    /**
     * Paper copies a command's node for each alias, so {@code /pl} is its own command named
     * {@code pl}. Adds to {@code names} each entry's command that runs the same code.
     */
    private boolean sameCommandAsAnEntry(CommandCostRules rules, Command typed, Set<String> names) {
        Object identity = identity(typed);
        boolean found = false;
        for (String word : rules.commands()) {
            if (names.contains(word)) continue;
            Command other = lookup(word);
            if (other != null && (other == typed || Objects.equals(identity(other), identity))) {
                names.add(word);
                found = true;
            }
        }
        return found;
    }

    private Object identity(Command command) {
        if (identities.size() > 512) identities.clear();
        return identities.computeIfAbsent(command, CommandMapBridge::canonicalCommandIdentity);
    }

    private @Nullable Command lookup(String label) {
        Function<String, Command> custom = commandLookup;
        if (custom != null) return custom.apply(label);
        CommandMap map = commandMap;
        if (map == null) {
            map = CommandMapBridge.resolveCommandMapDirect(plugin.getServer());
            commandMap = map;
        }
        return map == null ? null : map.getCommand(label);
    }

    private void warnOnce(String key, String message) {
        if (warned.add(key) && plugin.logger() != null) {
            plugin.logger().warning(message);
        }
    }

    private void reportResult(Player player, String display, Money price, PaidActionResult result) {
        if (!player.isOnline()) return;
        switch (result.status()) {
            case CAPTURED, CAPTURE_DEFERRED -> UtilitySupport.send(plugin, player, Messages.COMMAND_POLICY_CHARGED,
                    "{command}", display, "{price}", formatMoney(price));
            case INSUFFICIENT_FUNDS -> UtilitySupport.send(plugin, player, Messages.COMMAND_POLICY_INSUFFICIENT_FUNDS,
                    "{command}", display, "{price}", formatMoney(price));
            case BUSY -> UtilitySupport.send(plugin, player, Messages.COMMAND_POLICY_BUSY);
            case UNAVAILABLE, STORAGE_ERROR, UNKNOWN_RESERVE, RESERVATION_REFUSED ->
                    UtilitySupport.send(plugin, player, Messages.ECO_UNAVAILABLE);
            case RELEASED, RELEASE_DEFERRED -> {
                // Delivery/precheck already explained the refusal and the hold was released.
            }
        }
    }

    public long remainingCooldownMillis(UUID playerId, String action) {
        Map<String, Long> map = cooldowns.get(playerId);
        if (map == null) return 0L;
        String key = CommandActionPolicy.normalizeKey(action);
        Long expiresAt = map.get(key);
        if (expiresAt == null) return 0L;
        long remaining = expiresAt - clock.getAsLong();
        if (remaining <= 0L) {
            map.remove(key, expiresAt);
            return 0L;
        }
        return remaining;
    }

    private void recordCooldown(UUID playerId, String action, long cooldownMillis) {
        if (cooldownMillis <= 0L) return;
        long expiresAt = clock.getAsLong() + cooldownMillis;
        cooldowns.computeIfAbsent(playerId, ignored -> new ConcurrentHashMap<>()).put(action, expiresAt);
        if (repository == null || io == null || closed) return;
        try {
            io.execute(() -> {
                if (closed) return;
                try {
                    repository.save(playerId, action, expiresAt);
                } catch (SQLException | RuntimeException failure) {
                    if (plugin.logger() != null) {
                        plugin.logger().warning("Could not persist command cooldown for " + playerId + " (" + action + "): " + failure.getMessage());
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
            // In-memory cooldown still protects the active session.
        }
    }

    private void loadPlayer(UUID playerId) {
        if (repository == null || io == null) {
            loaded.add(playerId);
            return;
        }
        try {
            io.execute(() -> {
                if (closed) return;
                try {
                    Map<String, Long> active = repository.loadActive(playerId, clock.getAsLong());
                    Map<String, Long> target = cooldowns.computeIfAbsent(playerId, ignored -> new ConcurrentHashMap<>());
                    for (var entry : active.entrySet()) {
                        target.merge(entry.getKey(), entry.getValue(), Math::max);
                    }
                    loaded.add(playerId);
                } catch (SQLException | RuntimeException failure) {
                    if (plugin.logger() != null) {
                        plugin.logger().warning("Could not load command cooldowns for " + playerId + ": " + failure.getMessage());
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Leave unloaded so cooldown-gated commands report loading rather than bypassing.
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        loadPlayer(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (repository != null) {
            loaded.remove(id);
            cooldowns.remove(id);
        }
    }

    private static boolean bypassesCost(Player player, String action) {
        return player.hasPermission(CommandActionPolicy.PERMISSION_BYPASS_COST)
                || player.hasPermission(CommandActionPolicy.bypassCostPermission(action));
    }

    private static boolean bypassesCooldown(Player player, String action) {
        return player.hasPermission(CommandActionPolicy.PERMISSION_BYPASS_COOLDOWN)
                || player.hasPermission(CommandActionPolicy.bypassCooldownPermission(action));
    }

    private String formatMoney(Money amount) {
        if (plugin.getModuleManager() != null
                && plugin.getModuleManager().getModule("economy") instanceof EconomyModule eco
                && eco.isEnabled() && eco.runtime() != null) {
            return eco.runtime().display().format(amount);
        }
        return EconomyDisplay.DEFAULT.format(amount);
    }

    private static String formatDuration(long millis) {
        long seconds = Math.max(1L, (millis + 999L) / 1000L);
        if (seconds < 60L) return seconds + "s";
        long minutes = seconds / 60L;
        long remSeconds = seconds % 60L;
        if (minutes < 60L) return remSeconds == 0 ? minutes + "m" : minutes + "m " + remSeconds + "s";
        long hours = minutes / 60L;
        long remMinutes = minutes % 60L;
        return remMinutes == 0 ? hours + "h" : hours + "h " + remMinutes + "m";
    }

    private static CommandActionPolicy readPolicySafe(PluginStart plugin) {
        try {
            return readPolicy(plugin.getConfig());
        } catch (IllegalArgumentException invalid) {
            if (plugin.logger() != null) {
                plugin.logger().warning("Invalid command-policy configuration (" + invalid.getMessage() + "); using free defaults.");
            }
            return CommandActionPolicy.empty();
        }
    }

    /** Strictly parses {@code command-policy.actions}; throws {@link IllegalArgumentException} on malformed config. */
    public static CommandActionPolicy readPolicy(@Nullable ConfigurationSection root) {
        if (root == null) return CommandActionPolicy.empty();
        Object rawSection = root.get("command-policy");
        if (rawSection == null) return CommandActionPolicy.empty();
        if (!(rawSection instanceof ConfigurationSection policySection)) {
            throw new IllegalArgumentException("command-policy must be a configuration section");
        }
        Object rawActions = policySection.get("actions");
        if (rawActions == null) return CommandActionPolicy.empty();
        if (!(rawActions instanceof ConfigurationSection actionsSection)) {
            throw new IllegalArgumentException("command-policy.actions must be a configuration section");
        }
        Map<String, CommandActionPolicy.Rule> parsed = new LinkedHashMap<>();
        for (String key : actionsSection.getKeys(false)) {
            String normalized = CommandActionPolicy.normalizeKey(key);
            if (!CommandActionPolicy.SUPPORTED_ACTIONS.contains(normalized)) {
                throw new IllegalArgumentException("unsupported command-policy action '" + key + "'");
            }
            Object rawEntry = actionsSection.get(key);
            if (!(rawEntry instanceof ConfigurationSection entry)) {
                throw new IllegalArgumentException("command-policy.actions." + key + " must be a configuration section");
            }
            Money cost = parseCost(entry.get("cost"), "command-policy.actions." + key + ".cost");
            long cooldownMillis = parseCooldownMillis(entry.get("cooldown-seconds"),
                    "command-policy.actions." + key + ".cooldown-seconds");
            parsed.put(normalized, new CommandActionPolicy.Rule(cost, cooldownMillis));
        }
        return new CommandActionPolicy(parsed);
    }

    private static CommandCostRules readCommandRulesSafe(PluginStart plugin) {
        try {
            return readCommandRules(plugin.getConfig());
        } catch (IllegalArgumentException invalid) {
            if (plugin.logger() != null) {
                plugin.logger().warning("Invalid command-policy.commands (" + invalid.getMessage() + "); no command is priced until it is fixed.");
            }
            return CommandCostRules.EMPTY;
        }
    }

    /** Strictly parses {@code command-policy.commands}; throws {@link IllegalArgumentException} on malformed config. */
    public static CommandCostRules readCommandRules(@Nullable ConfigurationSection root) {
        if (root == null) return CommandCostRules.EMPTY;
        Object rawSection = root.get("command-policy");
        if (!(rawSection instanceof ConfigurationSection policySection)) return CommandCostRules.EMPTY;
        Object rawCommands = policySection.get("commands");
        if (rawCommands == null) return CommandCostRules.EMPTY;
        if (!(rawCommands instanceof ConfigurationSection commandsSection)) {
            throw new IllegalArgumentException("command-policy.commands must be a configuration section");
        }
        Map<String, CommandActionPolicy.Rule> parsed = new LinkedHashMap<>();
        for (String key : commandsSection.getKeys(false)) {
            String path = "command-policy.commands." + key;
            if (!(commandsSection.get(key) instanceof ConfigurationSection entry)) {
                throw new IllegalArgumentException(path + " needs cost and/or cooldown-seconds");
            }
            parsed.put(key, new CommandActionPolicy.Rule(parseCost(entry.get("cost"), path + ".cost"),
                    parseCooldownMillis(entry.get("cooldown-seconds"), path + ".cooldown-seconds")));
        }
        return CommandCostRules.of(parsed);
    }

    private static Money parseCost(@Nullable Object raw, String path) {
        if (raw == null) return new Money(0);
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) return new Money(0);
        try {
            return Money.parse(text, false);
        } catch (IllegalArgumentException bad) {
            throw new IllegalArgumentException(path + " must be a non-negative money amount, got '" + text + "'");
        }
    }

    private static long parseCooldownMillis(@Nullable Object raw, String path) {
        if (raw == null) return 0L;
        if (raw instanceof Number number) {
            double seconds = number.doubleValue();
            if (Double.isFinite(seconds) && seconds >= 0 && seconds <= CommandActionPolicy.MAX_COOLDOWN_MILLIS / 1000.0) {
                return Math.round(seconds * 1000.0);
            }
        }
        throw new IllegalArgumentException(path + " must be a finite number from 0 to 2592000");
    }
}
