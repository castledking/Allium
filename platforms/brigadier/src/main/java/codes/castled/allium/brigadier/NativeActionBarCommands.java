package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePermissions;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * {@code /actionbarmsg <player|all|@a|@r|@s> [-t:<time>] <message|-clear>} on Fabric and NeoForge.
 * Without {@code -t} the message shows once, for the few seconds the game keeps an action bar
 * message up; with it the message is sent again every two seconds until the time is up. It is
 * filled with placeholders for each player; colours need {@code allium.actionbar.color}.
 * {@code all}, {@code *} and {@code @a} also reach players who join while it lasts.
 */
public final class NativeActionBarCommands {
    static final String USAGE = "/actionbarmsg <player|all|@a|@r|@s> [-t:<time>] <message|-clear>";
    static final String PERMISSION = "allium.actionbarmsg";
    static final String COLOR = "allium.actionbar.color";
    static final long DEFAULT_MILLIS = 3_000L;
    static final long MAX_MILLIS = 24L * 60 * 60 * 1000;
    /** How often a lasting message is sent again; the game fades one out after about three seconds. */
    static final long RESEND_MILLIS = 2_000L;
    static final List<String> EVERYONE = Arrays.asList("all", "*", "@a");
    private static final Pattern CODES = Pattern.compile("[&§](#[0-9a-fA-F]{6}|[0-9a-fk-orxA-FK-ORX])");

    /** What a command line asks for: targets, how long, the text, or {@code clear}. */
    static final class Request {
        final String targets;
        final long millis;
        final boolean timed;
        final String message;
        final boolean clear;

        Request(String targets, long millis, boolean timed, String message, boolean clear) {
            this.targets = targets;
            this.millis = millis;
            this.timed = timed;
            this.message = message;
            this.clear = clear;
        }
    }

    /** A message: its text before placeholders, when it ends, when it is next sent and whether {@code -t} gave its time. */
    static final class Shown {
        final String template;
        final long until;
        final boolean timed;
        long next;

        Shown(String template, long until, boolean timed, long next) {
            this.template = template;
            this.until = until;
            this.timed = timed;
            this.next = next;
        }
    }

    /** Messages being shown, and the one for everyone that joiners get too. */
    static final class State {
        final LongSupplier clock;
        final Map<UUID, Shown> shown = new HashMap<UUID, Shown>();
        Shown broadcast;

        State(LongSupplier clock) {
            this.clock = clock;
        }
    }

    private static final State SHARED = new State(System::currentTimeMillis);

    private NativeActionBarCommands() {}

    static State shared() {
        return SHARED;
    }

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       NativeModeration.SessionState modState, SuggestionProvider<S> onlinePlayers) {
        register(dispatcher, platform, modState, onlinePlayers, SHARED);
    }

    static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                NativeModeration.SessionState modState, SuggestionProvider<S> onlinePlayers, State state) {
        if (!platform.supportsTimedActionBar()) return;
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<S>literal("allium:actionbarmsg")
                .requires(platform.operatorPermission(PERMISSION))
                .then(RequiredArgumentBuilder.<S, String>argument("arguments", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            String remaining = builder.getRemaining();
                            int space = remaining.indexOf(' ');
                            if (space < 0) {
                                String lower = remaining.toLowerCase(Locale.ROOT);
                                for (String each : new String[]{"all", "@a", "@r", "@s"}) {
                                    if (each.startsWith(lower)) builder.suggest(each);
                                }
                                return onlinePlayers.getSuggestions(ctx, builder);
                            }
                            if (remaining.indexOf(' ', space + 1) < 0) {
                                String word = remaining.substring(space + 1).toLowerCase(Locale.ROOT);
                                com.mojang.brigadier.suggestion.SuggestionsBuilder after = builder.createOffset(builder.getStart() + space + 1);
                                for (String each : new String[]{"-t:10", "-t:1m", "-clear"}) {
                                    if (each.startsWith(word)) after.suggest(each);
                                }
                                return after.buildFuture();
                            }
                            return builder.buildFuture();
                        })
                        .executes(ctx -> run(platform, modState, state, ctx.getSource(),
                                StringArgumentType.getString(ctx, "arguments")))),
                "actionbarmsg", "abm", "actionbarmessage");
    }

    /** Reads the words after the label; null when they do not make a request. */
    static Request parse(String[] args) {
        if (args.length < 2) return null;
        int at = 1;
        long millis = DEFAULT_MILLIS;
        boolean timed = false;
        if (args[at].toLowerCase(Locale.ROOT).startsWith("-t:")) {
            millis = duration(args[at].substring(3));
            if (millis <= 0) return null;
            timed = true;
            at++;
        }
        if (at >= args.length) return null;
        if (at == args.length - 1 && args[at].equalsIgnoreCase("-clear")) return new Request(args[0], 0, false, "", true);
        StringBuilder message = new StringBuilder();
        for (int i = at; i < args.length; i++) {
            if (i > at) message.append(' ');
            message.append(args[i]);
        }
        return message.toString().trim().isEmpty() ? null : new Request(args[0], millis, timed, message.toString(), false);
    }

    /** {@code 10} (seconds) or {@code 1m30s}; at most a day. 0 when it is neither. */
    static long duration(String raw) {
        long millis = raw.matches("\\d{1,9}") ? Long.parseLong(raw) * 1000L : NativeModeration.parseDurationMillis(raw);
        return millis <= 0 || millis > MAX_MILLIS ? 0 : millis;
    }

    /** The text as shown: as written with colours allowed, else without its colour codes. */
    static String template(String message, boolean colours) {
        return colours ? message : CODES.matcher(message).replaceAll("");
    }

    static <S, P> int run(NativePlatform<S, P> platform, NativeModeration.SessionState modState, State state,
                          S source, String arguments) {
        String trimmed = arguments.trim();
        Request request = parse(trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+"));
        if (request == null) return usage(platform, source);
        String targets = request.targets.toLowerCase(Locale.ROOT);
        boolean everyone = EVERYONE.contains(targets);
        List<P> players = everyone ? new ArrayList<P>(platform.onlinePlayers(source)) : resolve(platform, modState, source, request.targets);
        if (players == null) return usage(platform, source);
        if (players.isEmpty() && !everyone) {
            if (request.targets.contains(",") || request.targets.startsWith("@")) {
                say(platform, source, "utility.actionbarmsg.no-targets", "{prefix} &cNo online player matches that.");
            } else {
                say(platform, source, "error.player-not-found", "{prefix} &cPlayer &f{player} &cnot found.", "{player}", request.targets);
            }
            return 0;
        }
        String described = describe(platform, source, players, everyone);
        if (request.clear) {
            synchronized (state) {
                if (everyone) state.broadcast = null;
                for (P player : players) state.shown.remove(platform.id(player));
            }
            for (P player : players) platform.sendActionBar(player, "");
            say(platform, source, "utility.actionbarmsg.cleared", "{prefix} &aCleared the action bar message of &f{targets}&a.",
                    "{targets}", described);
            return players.size();
        }
        P sender = platform.playerOrNull(source);
        boolean colours = sender == null || NativePermissions.has(platform.id(sender), COLOR, platform.isGamemaster(source));
        String template = template(request.message, colours);
        long now = state.clock.getAsLong();
        long until = now + request.millis;
        synchronized (state) {
            if (everyone) state.broadcast = new Shown(template, until, request.timed, 0);
            for (P player : players) {
                // Without -t the game's own few seconds are its time, so it is sent once.
                if (request.timed) state.shown.put(platform.id(player), new Shown(template, until, true, now + RESEND_MILLIS));
                else state.shown.remove(platform.id(player));
            }
        }
        for (P player : players) show(platform, player, template);
        String duration = request.timed
                ? NativeMessages.text(platform, source, "utility.actionbarmsg.for", " &afor &f{time}",
                        "{time}", NativeModeration.formatDuration(request.millis))
                : "";
        say(platform, source, "utility.actionbarmsg.shown", "{prefix} &aShowing that in the action bar of &f{targets}&a{duration}.",
                "{targets}", described, "{duration}", duration);
        return players.size();
    }

    private static <S, P> int usage(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", USAGE);
        return 0;
    }

    /** A name, names split by commas, {@code @r} or {@code @s}, among players the sender can see; null for another selector. */
    static <S, P> List<P> resolve(NativePlatform<S, P> platform, NativeModeration.SessionState modState, S source, String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        P self = platform.playerOrNull(source);
        if (lower.equals("@s")) return self == null ? null : Collections.singletonList(self);
        boolean seesVanished = platform.isGamemaster(source);
        if (lower.equals("@r")) {
            List<P> visible = new ArrayList<P>();
            for (P player : platform.onlinePlayers(source)) {
                if (seesVanished || !modState.isVanished(platform.id(player))) visible.add(player);
            }
            return visible.isEmpty() ? Collections.<P>emptyList()
                    : Collections.singletonList(visible.get(ThreadLocalRandom.current().nextInt(visible.size())));
        }
        if (lower.startsWith("@")) return null;
        Set<P> found = new LinkedHashSet<P>();
        for (String name : raw.split(",")) {
            if (name.trim().isEmpty()) continue;
            P player = NativeCommands.findPlayerSilently(platform, source, name.trim());
            if (player != null && (seesVanished || !modState.isVanished(platform.id(player)))) found.add(player);
        }
        return new ArrayList<P>(found);
    }

    private static <S, P> String describe(NativePlatform<S, P> platform, S source, List<P> players, boolean everyone) {
        if (everyone) return NativeMessages.text(platform, source, "utility.actionbarmsg.everyone", "&feveryone");
        if (players.size() == 1) return platform.name(players.get(0));
        return NativeMessages.text(platform, source, "utility.actionbarmsg.players", "&f{count} players",
                "{count}", String.valueOf(players.size()));
    }

    private static <S, P> void show(NativePlatform<S, P> platform, P player, String template) {
        String text = platform.expandPlaceholders(platform.sourceOf(player), template);
        platform.sendActionBar(player, NativeConfig.formatColors(text == null ? template : text));
    }

    /** Sends timed messages again and takes ended ones away; called every tick. */
    public static <S, P> void tick(NativePlatform<S, P> platform, S console) {
        tick(platform, console, SHARED);
    }

    static <S, P> void tick(NativePlatform<S, P> platform, S console, State state) {
        Map<UUID, String> due;
        synchronized (state) {
            if (state.shown.isEmpty() && state.broadcast == null) return;
            long now = state.clock.getAsLong();
            if (state.broadcast != null && now >= state.broadcast.until) state.broadcast = null;
            due = new HashMap<UUID, String>();
            for (Iterator<Map.Entry<UUID, Shown>> it = state.shown.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<UUID, Shown> entry = it.next();
                Shown shown = entry.getValue();
                if (now >= shown.until) {
                    it.remove();
                    due.put(entry.getKey(), null);
                } else if (now >= shown.next) {
                    shown.next = now + RESEND_MILLIS;
                    due.put(entry.getKey(), shown.template);
                }
            }
        }
        if (due.isEmpty()) return;
        for (P player : platform.onlinePlayers(console)) {
            UUID id = platform.id(player);
            if (!due.containsKey(id)) continue;
            String template = due.get(id);
            // Ended: the last send would otherwise stay up for a few more seconds.
            if (template == null) platform.sendActionBar(player, "");
            else show(platform, player, template);
        }
    }

    /** A player who joins while a message for everyone lasts sees it too. */
    public static <S, P> void joined(NativePlatform<S, P> platform, P player) {
        joined(platform, player, SHARED);
    }

    static <S, P> void joined(NativePlatform<S, P> platform, P player, State state) {
        String template;
        synchronized (state) {
            Shown broadcast = state.broadcast;
            long now = state.clock.getAsLong();
            if (broadcast == null) return;
            if (now >= broadcast.until) {
                state.broadcast = null;
                return;
            }
            if (broadcast.timed) state.shown.put(platform.id(player), new Shown(broadcast.template, broadcast.until, true, now + RESEND_MILLIS));
            template = broadcast.template;
        }
        show(platform, player, template);
    }
}
