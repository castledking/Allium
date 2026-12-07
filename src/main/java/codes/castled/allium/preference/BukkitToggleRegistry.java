package codes.castled.allium.preference;

import codes.castled.allium.PluginStart;
import codes.castled.allium.api.PlayerToggles;
import codes.castled.allium.broadcast.BroadcastService;
import codes.castled.allium.message.Messages;
import codes.castled.allium.module.EssentialsModule;
import codes.castled.allium.module.PreferencesModule;
import codes.castled.allium.module.TeleportModule;
import codes.castled.allium.player.TimedFlight;
import codes.castled.allium.scheduler.BukkitServerThread;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class BukkitToggleRegistry implements PlayerToggles, Listener {
    public static final String BROADCAST = "allium:broadcast";
    public static final String FLIGHT = "allium:flight";
    public static final String MENTIONS = "allium:mentions";
    /** Managing flight from /toggles; it never grants flight itself. */
    public static final String FLIGHT_PERMISSION = "allium.toggle.flight";

    /** A control whose value is live game state rather than a stored preference. */
    private record Live(Predicate<Player> value, BiFunction<Player, Boolean, CompletionStage<Result>> set) {}

    private record Control(String id, String key, String permission, @Nullable Plugin owner,
                           @Nullable PreferenceKey flag, Predicate<Player> available,
                           Supplier<String> label, Supplier<String> help, BooleanSupplier fallback,
                           @Nullable Live live) {
        boolean matches(String input) {
            return id.equals(input) || key.equals(input);
        }

        boolean active() {
            return owner == null || owner.isEnabled();
        }
    }

    private final PluginStart plugin;
    private final List<Control> controls = new CopyOnWriteArrayList<>();

    public BukkitToggleRegistry(PluginStart plugin) {
        this.plugin = plugin;
        builtin("tpa", "tptoggle", PreferenceKey.ACCEPT_TELEPORT_REQUESTS, Messages.TOGGLE_TPA, Messages.TOGGLE_TPA_HELP);
        builtin("msg", "msgtoggle", PreferenceKey.ACCEPT_MESSAGES, Messages.TOGGLE_MSG, Messages.TOGGLE_MSG_HELP);
        builtin("pay", "paytoggle", PreferenceKey.ACCEPT_PAYMENTS, Messages.TOGGLE_PAY, Messages.TOGGLE_PAY_HELP);
        controls.add(new Control(BROADCAST, "broadcast", "allium.toggle.broadcast", null, null,
                player -> player.hasPermission(BroadcastService.PERMISSION_RECEIVE),
                () -> message(Messages.TOGGLE_BROADCAST), () -> message(Messages.TOGGLE_BROADCAST_HELP),
                () -> preferences().map(PreferencesModule::broadcastDefault).orElse(true), null));
        controls.add(new Control(MENTIONS, "mentions", "allium.toggle.mentions", null, null, this::mentionsAvailable,
                () -> message(Messages.TOGGLE_MENTIONS), () -> message(Messages.TOGGLE_MENTIONS_HELP), () -> true, null));
        controls.add(new Control(FLIGHT, "flight", FLIGHT_PERMISSION, null, null, this::flightAvailable,
                () -> message(Messages.TOGGLE_FLIGHT), () -> message(Messages.TOGGLE_FLIGHT_HELP), () -> false,
                new Live(this::flying, this::setFlight)));
    }

    private void builtin(String key, String command, PreferenceKey flag, Messages label, Messages help) {
        controls.add(new Control("allium:" + key, key, "allium.toggle." + key, null, flag,
                player -> player.hasPermission("allium." + command)
                        && !plugin.getCommandManager().getFamilyPolicy().isDisabled(command)
                        && plugin.getServer().getPluginCommand("allium:" + command) != null,
                () -> message(label), () -> message(help), () -> true, null));
    }

    @Override
    public synchronized AutoCloseable register(Plugin owner, Definition definition) {
        Objects.requireNonNull(owner);
        String id = definition.id();
        String label = definition.shortLabel();
        if (id.length() > 128 || !id.matches("[a-z0-9_-]+:[a-z0-9_.-]+")
                || !id.startsWith(owner.getName().toLowerCase(Locale.ROOT) + ":") || id.startsWith("allium:")) {
            throw new IllegalArgumentException("Invalid toggle ID for " + owner.getName() + ": " + id);
        }
        if (label != null && (!label.matches("[a-z0-9_-]+") || label.equals("flight"))) {
            throw new IllegalArgumentException("Invalid or reserved toggle label: " + label);
        }
        if (definition.label().isBlank() || definition.help().isBlank()) {
            throw new IllegalArgumentException("A toggle requires a label and help text");
        }
        String key = label == null ? id : label;
        controls.removeIf(control -> !control.active());
        if (controls.stream().anyMatch(control -> control.matches(id) || control.matches(key))) {
            throw new IllegalArgumentException("Duplicate toggle ID or label: " + key);
        }
        var control = new Control(id, key, "allium.toggle." + (label == null ? id.replace(':', '.') : label), owner,
                null, Objects.requireNonNull(definition.available()), definition::label, definition::help, definition::defaultValue,
                null);
        controls.add(control);
        return () -> controls.remove(control);
    }

    @EventHandler
    public void addonDisabled(PluginDisableEvent event) {
        controls.removeIf(control -> control.owner() == event.getPlugin());
    }

    private String message(Messages key) {
        return plugin.getMessageManager().resolve(key);
    }

    public Optional<PreferencesModule> preferences() {
        var module = plugin.getModuleManager().getModule("preferences");
        return module instanceof PreferencesModule preferences && preferences.isEnabled()
                ? Optional.of(preferences) : Optional.empty();
    }

    private boolean allowed(Player player, Control control) {
        return control.active() && player.hasPermission("allium.toggles")
                && player.hasPermission(control.permission()) && control.available().test(player);
    }

    public List<String> keys(Player player) {
        if (preferences().isEmpty()) return List.of();
        return controls.stream().filter(control -> allowed(player, control)).map(Control::key).toList();
    }

    public boolean acceptsKey(Player player, String input) {
        return preferences().isPresent() && controls.stream().anyMatch(control ->
                control.matches(input.toLowerCase(Locale.ROOT)) && allowed(player, control));
    }

    public Optional<String> label(Player player, String input) {
        return find(input).filter(control -> allowed(player, control)).map(control -> control.label().get());
    }

    private Optional<Control> find(String key) {
        String normalized = key.toLowerCase(Locale.ROOT);
        return controls.stream().filter(control -> control.matches(normalized)).findFirst();
    }

    public Optional<Boolean> value(Player player, String key) {
        return find(key).filter(control -> allowed(player, control)).flatMap(control -> control.live() != null
                ? Optional.of(control.live().value().test(player))
                : preferences().flatMap(preferences -> preferences.sessions().confirmed(player.getUniqueId())
                        .map(stored -> value(preferences, stored, control))));
    }

    @Override
    public List<View> list(Player player) {
        var preferences = preferences().orElse(null);
        if (preferences == null) return List.of();
        var stored = preferences.sessions().confirmed(player.getUniqueId()).orElse(null);
        if (stored == null) return List.of();
        return controls.stream().filter(control -> allowed(player, control))
                .map(control -> new View(control.id(), control.key(), control.label().get(), control.help().get(),
                        control.live() != null ? control.live().value().test(player) : value(preferences, stored, control)))
                .toList();
    }

    private static boolean value(PreferencesModule preferences, StoredPreferences stored, Control control) {
        return control.flag() == null ? stored.toggleOverrides().getOrDefault(control.id(), control.fallback().getAsBoolean())
                : preferences.sessions().flag(stored, control.flag());
    }

    @Override
    public CompletionStage<Result> set(Player player, String key, @Nullable Boolean requested) {
        var control = find(key).orElse(null);
        if (control == null || !allowed(player, control) || plugin.getCommandManager().getFamilyPolicy().isDisabled("toggle")) {
            return CompletableFuture.completedFuture(new Result(Outcome.DENIED, null));
        }
        if (control.live() != null) return control.live().set().apply(player, requested);
        var preferences = preferences().orElse(null);
        if (preferences == null) return CompletableFuture.completedFuture(new Result(Outcome.UNAVAILABLE, null));
        var sessions = preferences.sessions();
        var id = player.getUniqueId();
        Optional<PreferenceSessions.BooleanEdit> pending;
        if (control.flag() == PreferenceKey.ACCEPT_TELEPORT_REQUESTS
                && plugin.getModuleManager().getModule("teleport") instanceof TeleportModule teleport) {
            pending = teleport.teleports().changeRequests(preferences, id, requested);
        } else if (control.flag() != null) {
            pending = sessions.setFlag(id, control.flag(), requested);
        } else {
            pending = sessions.setToggle(id, control.id(), control.fallback().getAsBoolean(), requested);
        }
        if (pending.isEmpty()) return CompletableFuture.completedFuture(new Result(Outcome.UNAVAILABLE, null));
        var edit = pending.get();
        return edit.saved().handle((saved, error) -> {
            if (!sessions.isCurrent(id, edit.generation()) || !control.active() || !controls.contains(control)) {
                return new Result(Outcome.UNAVAILABLE, null);
            }
            return error == null ? new Result(saved.changed() ? Outcome.APPLIED : Outcome.UNCHANGED, saved.value())
                    : new Result(Outcome.FAILED, null);
        });
    }

    /** Shown while chat mentions are on and the player can be mentioned. */
    private boolean mentionsAvailable(Player player) {
        return player.hasPermission(codes.castled.allium.chat.ChatService.RECEIVE_MENTION)
                && plugin.getModuleManager() != null
                && plugin.getModuleManager().getModule("chat") instanceof codes.castled.allium.module.ChatModule chat
                && chat.isEnabled() && chat.chat() != null && chat.chat().settings().mentionsEnabled();
    }

    // -- Flight: Allium's own flight, unlimited (allium.fly) or timed (banked time) -------------------

    private Optional<EssentialsModule> essentials() {
        return plugin.getModuleManager() != null
                && plugin.getModuleManager().getModule("essentials") instanceof EssentialsModule module && module.isEnabled()
                ? Optional.of(module) : Optional.empty();
    }

    private @Nullable TimedFlight timedFlight() {
        return essentials().map(EssentialsModule::timedFlight).orElse(null);
    }

    /**
     * Shown to a player who can fly through Allium right now: with {@code allium.fly}, or with
     * banked timed flight, in survival or adventure (creative and spectator fly anyway).
     */
    private boolean flightAvailable(Player player) {
        if (plugin.getCommandManager().getFamilyPolicy().isDisabled("fly")
                || plugin.getServer().getPluginCommand("allium:fly") == null || essentials().isEmpty()) {
            return false;
        }
        GameMode mode = player.getGameMode();
        if (mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR) return false;
        if (player.hasPermission("allium.fly")) return true;
        TimedFlight timed = timedFlight();
        return timed != null && (timed.active(player.getUniqueId()) || timed.seconds(player.getUniqueId()) > 0);
    }

    private boolean flying(Player player) {
        if (player.hasPermission("allium.fly")) return player.getAllowFlight();
        TimedFlight timed = timedFlight();
        return timed != null && timed.active(player.getUniqueId());
    }

    /** As {@code /fly} does: unlimited flight for {@code allium.fly}, else timed flight. */
    private CompletionStage<Result> setFlight(Player player, @Nullable Boolean requested) {
        CompletableFuture<Result> result = new CompletableFuture<>();
        BukkitServerThread.onOwner(plugin, plugin.getScheduler(), player, () -> {
            try {
                result.complete(applyFlight(player, requested));
            } catch (RuntimeException failure) {
                plugin.logger().warning("Could not change flight for " + player.getName() + ": " + failure.getMessage());
                result.complete(new Result(Outcome.FAILED, null));
            }
        });
        return result;
    }

    private Result applyFlight(Player player, @Nullable Boolean requested) {
        if (!player.isOnline()) return new Result(Outcome.UNAVAILABLE, null);
        if (!flightAvailable(player)) return new Result(Outcome.DENIED, null);
        boolean current = flying(player);
        boolean wanted = requested == null ? !current : requested;
        if (wanted == current) return new Result(Outcome.UNCHANGED, current);
        if (player.hasPermission("allium.fly")) {
            player.setAllowFlight(wanted);
            player.setFlying(wanted);
            essentials().map(EssentialsModule::flights).ifPresent(flights -> flights.changed(player));
            return new Result(Outcome.APPLIED, wanted);
        }
        TimedFlight timed = timedFlight();
        if (timed == null) return new Result(Outcome.UNAVAILABLE, null);
        return switch (timed.toggle(player)) {
            case ON -> new Result(Outcome.APPLIED, true);
            case OFF -> new Result(Outcome.APPLIED, false);
            case NONE -> new Result(Outcome.DENIED, null);
            case LOADING -> new Result(Outcome.UNAVAILABLE, null);
        };
    }
}
