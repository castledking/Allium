package codes.castled.allium.brigadier;

import codes.castled.allium.portable.ConfigLayout;
import codes.castled.allium.portable.NativeYaml;
import codes.castled.allium.restart.RestartTiming;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

import static codes.castled.allium.brigadier.NativeCommands.requirePlayer;
import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * Scheduled restarts on native Fabric and NeoForge, from the same {@code autorestart.yml} and lang keys
 * as Paper: restarts at the configured times of day (off by default), a countdown, the pre-restart
 * commands, {@code /autorestart} ({@code /ar}) for operators and {@code /voterestart} for everyone.
 * The server stops through vanilla's {@code /stop}; a host script or panel brings it back up.
 * Driven by the server tick, on the server thread.
 */
public final class NativeAutoRestart {
    private static final NativeAutoRestart SHARED = new NativeAutoRestart(System::currentTimeMillis);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("H:mm").withResolverStyle(ResolverStyle.STRICT);
    static final long VOTE_MILLIS = 60_000L;
    static final long VOTE_RESTART_SECONDS = 120L;

    /** What autorestart.yml says, read on the first tick and by {@code /ar reload}. */
    static final class Settings {
        boolean enabled;
        ZoneId zone = ZoneId.of("UTC");
        final List<LocalTime> times = new ArrayList<LocalTime>();
        final List<String> preCommands = new ArrayList<String>();
        int commandDelay = 30;
        final Set<Integer> countdown = new LinkedHashSet<Integer>();
        boolean save = true;
        boolean finalMessage = true;

        static Settings read(NativeYaml yaml) {
            Settings settings = new Settings();
            settings.enabled = yaml.getBoolean("enabled", false);
            settings.zone = ZoneId.of(yaml.getString("timezone", "UTC").trim());
            for (String time : yaml.getStringList("times")) {
                LocalTime parsed = LocalTime.parse(time.trim(), CLOCK);
                if (!settings.times.contains(parsed)) settings.times.add(parsed);
            }
            settings.preCommands.addAll(yaml.getStringList("pre-commands"));
            settings.commandDelay = Math.max(0, yaml.getInt("command-delay", 30));
            for (String second : yaml.getStringList("countdown-times")) settings.countdown.add(Integer.parseInt(second.trim()));
            settings.save = yaml.getBoolean("save-before-restart", true);
            settings.finalMessage = yaml.getBoolean("send-final-server-stopped-message", true);
            return settings;
        }

        /** The next configured restart after {@code now}, or null when restarts are off. */
        Instant next(Instant now) {
            if (!enabled || times.isEmpty()) return null;
            LocalDate date = now.atZone(zone).toLocalDate();
            Instant best = null;
            for (LocalTime time : times) {
                Instant at = date.atTime(time).atZone(zone).toInstant();
                if (!at.isAfter(now)) at = date.plusDays(1).atTime(time).atZone(zone).toInstant();
                if (best == null || at.isBefore(best)) best = at;
            }
            return best;
        }
    }

    /** A restart under way: when, whether the pre-commands run, and whether it only rehearses. */
    static final class Plan {
        final long deadline;
        final boolean preCommands;
        final boolean dryRun;

        Plan(long deadline, boolean preCommands, boolean dryRun) {
            this.deadline = deadline;
            this.preCommands = preCommands;
            this.dryRun = dryRun;
        }
    }

    private final LongSupplier clock;
    private Settings settings;
    private boolean loaded;
    private Plan plan;
    private long lastSeconds = -1;
    private boolean prepared;
    private boolean stopping;
    private Map<UUID, Boolean> votes;
    private long voteEnds;

    NativeAutoRestart(LongSupplier clock) {
        this.clock = clock;
    }

    public static NativeAutoRestart shared() {
        return SHARED;
    }

    // -- commands ---------------------------------------------------------------------------------

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform, NativeAutoRestart restart) {
        LiteralArgumentBuilder<S> ar = LiteralArgumentBuilder.<S>literal("allium:autorestart")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> restart.help(platform, ctx.getSource()))
                .then(LiteralArgumentBuilder.<S>literal("help").executes(ctx -> restart.help(platform, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("time").executes(ctx -> restart.status(platform, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("status").executes(ctx -> restart.status(platform, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("stop").executes(ctx -> restart.stop(platform, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("reload").executes(ctx -> restart.reload(platform, ctx.getSource())))
                .then(LiteralArgumentBuilder.<S>literal("now")
                        .executes(ctx -> restart.now(platform, ctx.getSource(), ""))
                        .then(RequiredArgumentBuilder.<S, String>argument("delay", StringArgumentType.greedyString())
                                .executes(ctx -> restart.now(platform, ctx.getSource(), StringArgumentType.getString(ctx, "delay")))))
                .then(LiteralArgumentBuilder.<S>literal("vote")
                        .executes(ctx -> restart.vote(platform, ctx.getSource(), "yes"))
                        .then(RequiredArgumentBuilder.<S, String>argument("choice", StringArgumentType.word())
                                .executes(ctx -> restart.vote(platform, ctx.getSource(), StringArgumentType.getString(ctx, "choice")))));
        NativeCommandTree.register(dispatcher, ar, "autorestart", "ar");

        LiteralArgumentBuilder<S> voteRestart = LiteralArgumentBuilder.<S>literal("allium:voterestart")
                .executes(ctx -> platform.isGamemaster(ctx.getSource()) && restart.votes == null
                        ? restart.vote(platform, ctx.getSource(), "start") : restart.prompt(platform, ctx.getSource()))
                .then(RequiredArgumentBuilder.<S, String>argument("choice", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            for (String choice : Arrays.asList("start", "yes", "no")) {
                                if (choice.startsWith(builder.getRemaining().toLowerCase(Locale.ROOT))) builder.suggest(choice);
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> restart.vote(platform, ctx.getSource(), StringArgumentType.getString(ctx, "choice"))));
        NativeCommandTree.register(dispatcher, voteRestart, "voterestart");
    }

    private <S, P> int help(NativePlatform<S, P> platform, S source) {
        say(platform, source, "autorestart.help",
                "{prefix} &f/ar help &7| &f/ar time &7| &f/ar now [delay] [--dry-run] &7| &f/ar stop &7| &f/ar reload &7| &f/ar vote [start|yes|no]");
        return 1;
    }

    <S, P> int status(NativePlatform<S, P> platform, S source) {
        loadIfNeeded(platform, source);
        if (plan == null) {
            say(platform, source, "autorestart.no-restart-scheduled", "{prefix} &7No restart is scheduled.");
            return 0;
        }
        say(platform, source, "autorestart.time-remaining", "{prefix} &7Next restart in &f{time}&7.",
                "{time}", RestartTiming.format(secondsLeft(plan)));
        return 1;
    }

    private <S, P> int stop(NativePlatform<S, P> platform, S source) {
        if (plan == null) {
            say(platform, source, "autorestart.no-restart-scheduled", "{prefix} &7No restart is scheduled.");
            return 0;
        }
        plan = null;
        broadcast(platform, source, "autorestart.cancelled", "{prefix} &aThe scheduled restart was cancelled.");
        return 1;
    }

    private <S, P> int reload(NativePlatform<S, P> platform, S source) {
        if (!load(platform, source)) {
            say(platform, source, "autorestart.config-error", "{prefix} &cCould not load autorestart.yml. Check the server log.");
            return 0;
        }
        say(platform, source, "autorestart.reloaded", "{prefix} &aReloaded autorestart.yml.");
        return 1;
    }

    private <S, P> int now(NativePlatform<S, P> platform, S source, String raw) {
        loadIfNeeded(platform, source);
        boolean dryRun = false;
        StringBuilder time = new StringBuilder();
        for (String word : raw.trim().split("\\s+")) {
            if (word.equalsIgnoreCase("--dry-run")) dryRun = true;
            else time.append(word);
        }
        long delay;
        try {
            delay = time.length() == 0 ? 0 : RestartTiming.delaySeconds(time.toString());
        } catch (IllegalArgumentException invalid) {
            say(platform, source, "autorestart.invalid-time-format", "{prefix} &cEnter a delay such as 30s, 5m, or 1h.");
            return 0;
        }
        schedule(new Plan(clock.getAsLong() + delay * 1000L, false, dryRun));
        if (dryRun) {
            broadcast(platform, source, "autorestart.dry-run", "{prefix} &eRestart dry run begins in {time}.",
                    "{time}", RestartTiming.format(delay));
        } else if (delay > 0) {
            broadcast(platform, source, "autorestart.scheduled", "{prefix} &eServer restart scheduled in {time}.",
                    "{time}", RestartTiming.format(delay));
        }
        return 1;
    }

    private <S, P> int prompt(NativePlatform<S, P> platform, S source) {
        if (votes == null) return status(platform, source);
        say(platform, source, "autorestart.vote-prompt", "{prefix} &eVote on a server restart with /voterestart yes or /voterestart no.");
        return 1;
    }

    <S, P> int vote(NativePlatform<S, P> platform, S source, String raw) {
        String choice = raw.toLowerCase(Locale.ROOT);
        if (choice.equals("start")) {
            if (!platform.isGamemaster(source)) {
                say(platform, source, "error.no-permission", "{prefix} &cYou don't have permission to do that.");
                return 0;
            }
            if (votes != null || stopping) {
                say(platform, source, "autorestart.vote-already-active", "{prefix} &cA restart vote is already active.");
                return 0;
            }
            votes = new HashMap<UUID, Boolean>();
            voteEnds = clock.getAsLong() + VOTE_MILLIS;
            broadcast(platform, source, "autorestart.vote-prompt",
                    "{prefix} &eVote on a server restart with /voterestart yes or /voterestart no.");
            return 1;
        }
        if (!choice.equals("yes") && !choice.equals("no")) {
            say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", "/voterestart [start|yes|no]");
            return 0;
        }
        P player = requirePlayer(platform, source);
        if (player == null) return 0;
        if (votes == null) {
            say(platform, source, "autorestart.vote-none-active", "{prefix} &7No restart vote is active.");
            return 0;
        }
        if (votes.containsKey(platform.id(player))) {
            say(platform, source, "autorestart.vote-duplicate", "{prefix} &cYou already voted.");
            return 0;
        }
        votes.put(platform.id(player), choice.equals("yes"));
        say(platform, source, "autorestart.vote-cast", "{prefix} &aYour vote was counted: {vote}.", "{vote}", choice);
        return 1;
    }

    // -- the clock --------------------------------------------------------------------------------

    /** Called every server tick: loads the settings once, counts down, and restarts when the time comes. */
    public <S, P> void tick(NativePlatform<S, P> platform, S console) {
        loadIfNeeded(platform, console);
        if (votes != null && clock.getAsLong() >= voteEnds) finishVote(platform, console);
        Plan active = plan;
        if (active == null || stopping) return;
        long seconds = secondsLeft(active);
        if (seconds == lastSeconds) return;
        long previous = lastSeconds;
        lastSeconds = seconds;
        Settings current = settings;
        if (active.preCommands && !prepared && current != null && seconds <= current.commandDelay) {
            prepared = true;
            for (String command : current.preCommands) run(platform, console, command);
            if (plan != active) return;
        }
        if (seconds == 0) {
            plan = null;
            if (active.dryRun) {
                broadcast(platform, console, "autorestart.dry-complete", "{prefix} &aRestart dry run complete.");
                scheduleDaily();
            } else {
                restartNow(platform, console);
            }
            return;
        }
        if (current != null && previous > seconds) {
            for (int mark : current.countdown) {
                if (mark > 0 && mark >= seconds && mark < previous) {
                    broadcast(platform, console, "autorestart.countdown", "{prefix} &eServer restarting in {time} second{plural}.",
                            "{time}", Long.toString(seconds), "{plural}", seconds == 1 ? "" : "s");
                    break;
                }
            }
        }
    }

    private <S, P> void finishVote(NativePlatform<S, P> platform, S console) {
        int yes = 0;
        for (Boolean vote : votes.values()) if (vote) yes++;
        int no = votes.size() - yes;
        votes = null;
        if (yes > no) {
            broadcast(platform, console, "autorestart.vote-passed",
                    "{prefix} &aRestart vote passed ({yes} yes, {no} no). Restarting within two minutes.",
                    "{yes}", Integer.toString(yes), "{no}", Integer.toString(no));
            if (plan == null || secondsLeft(plan) > VOTE_RESTART_SECONDS) {
                schedule(new Plan(clock.getAsLong() + VOTE_RESTART_SECONDS * 1000L, false, false));
            }
        } else {
            broadcast(platform, console, "autorestart.vote-failed", "{prefix} &7Restart vote failed ({yes} yes, {no} no).",
                    "{yes}", Integer.toString(yes), "{no}", Integer.toString(no));
        }
    }

    private <S, P> void restartNow(NativePlatform<S, P> platform, S console) {
        stopping = true;
        votes = null;
        broadcast(platform, console, "autorestart.warning", "{prefix} &eThe server is restarting now.");
        Settings current = settings;
        if (current == null || current.save) run(platform, console, "save-all flush");
        if (current == null || current.finalMessage) {
            broadcast(platform, console, "autorestart.server-stopped-message", "{prefix} &7The server is shutting down for restart.");
        }
        String kick = platform.config(console).format("autorestart.kick-message", "&eThe server is restarting. Please rejoin in a moment.");
        for (P player : new ArrayList<P>(platform.onlinePlayers(console))) platform.kick(player, kick);
        run(platform, console, "stop");
    }

    private void schedule(Plan next) {
        plan = next;
        prepared = false;
        lastSeconds = secondsLeft(next);
    }

    private void scheduleDaily() {
        Settings current = settings;
        Instant next = current == null ? null : current.next(Instant.ofEpochMilli(clock.getAsLong()));
        if (next == null) plan = null;
        else schedule(new Plan(next.toEpochMilli(), true, false));
    }

    private <S, P> void loadIfNeeded(NativePlatform<S, P> platform, S source) {
        if (!loaded) load(platform, source);
    }

    /** Reads autorestart.yml and schedules the next daily restart; false (keeping the old settings) when unreadable. */
    <S, P> boolean load(NativePlatform<S, P> platform, S source) {
        loaded = true;
        try {
            settings = Settings.read(NativeYaml.load(ConfigLayout.featureFile(platform.dataDirectory(source), "autorestart.yml")));
        } catch (IOException | RuntimeException unreadable) {
            System.err.println("[Allium] Could not load autorestart.yml: " + unreadable.getMessage());
            return false;
        }
        if (plan == null || plan.preCommands) scheduleDaily();
        return true;
    }

    private long secondsLeft(Plan active) {
        return Math.max(0L, (active.deadline - clock.getAsLong() + 999L) / 1000L);
    }

    private static <S, P> void run(NativePlatform<S, P> platform, S console, String command) {
        String stripped = command.trim().replaceFirst("^/", "");
        if (stripped.isEmpty()) return;
        try {
            if (platform.runAsServer(console, stripped) == null) {
                System.err.println("[Allium] Could not run the restart command: " + stripped);
            }
        } catch (RuntimeException failed) {
            System.err.println("[Allium] The restart command " + stripped + " failed: " + failed.getMessage());
        }
    }

    private static <S, P> void broadcast(NativePlatform<S, P> platform, S source, String key, String fallback, String... placeholders) {
        String text = platform.config(source).format(key, fallback, placeholders);
        if (text != null && !text.isEmpty()) platform.broadcast(source, text);
    }

    /** Test hook: the seconds left on the restart under way, or -1 for none. */
    long secondsLeft() {
        return plan == null ? -1L : secondsLeft(plan);
    }

    /** Test hook: whether the server was told to stop. */
    boolean stopping() {
        return stopping;
    }
}
