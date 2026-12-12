package codes.castled.allium.brigadier;

import codes.castled.allium.essentials.DayTimes;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;

import static codes.castled.allium.brigadier.NativeCommands.requirePlayer;
import static codes.castled.allium.brigadier.NativeCommands.resolvePlayer;
import static codes.castled.allium.brigadier.NativeMessages.say;
import static codes.castled.allium.brigadier.NativeMessages.tell;

/**
 * {@code /ptime} and {@code /pweather} on native Fabric and NeoForge, for operators as on Bukkit: a
 * player's own clock and weather, shown only to them and kept until they leave. A time with {@code @}
 * is frozen; without it the player's clock keeps moving at that offset from the world's.
 */
public final class NativePlayerClockCommands {
    static final List<String> TIME_WORDS = Arrays.asList("list", "reset", "day", "noon", "sunset", "night", "midnight",
            "sunrise", "dawn", "@day", "@noon", "@sunset", "@night", "@midnight", "@sunrise", "@dawn");
    static final List<String> WEATHER_WORDS = Arrays.asList("list", "reset", "sun", "clear", "storm", "rain");

    private NativePlayerClockCommands() {}

    public static <S, P> void register(CommandDispatcher<S> dispatcher, NativePlatform<S, P> platform,
                                       SuggestionProvider<S> onlinePlayers) {
        LiteralArgumentBuilder<S> ptime = LiteralArgumentBuilder.<S>literal("allium:ptime")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> time(platform, ctx.getSource(), new String[0]))
                .then(RequiredArgumentBuilder.<S, String>argument("args", StringArgumentType.greedyString())
                        .suggests(words(TIME_WORDS, onlinePlayers))
                        .executes(ctx -> time(platform, ctx.getSource(), split(StringArgumentType.getString(ctx, "args")))));
        NativeCommandTree.register(dispatcher, ptime, "ptime", "playertime");

        LiteralArgumentBuilder<S> pweather = LiteralArgumentBuilder.<S>literal("allium:pweather")
                .requires(platform.gamemasterRequirement())
                .executes(ctx -> weather(platform, ctx.getSource(), new String[0]))
                .then(RequiredArgumentBuilder.<S, String>argument("args", StringArgumentType.greedyString())
                        .suggests(words(WEATHER_WORDS, onlinePlayers))
                        .executes(ctx -> weather(platform, ctx.getSource(), split(StringArgumentType.getString(ctx, "args")))));
        NativeCommandTree.register(dispatcher, pweather, "pweather", "playerweather");
    }

    /** The first word from {@code first}, then a player name or {@code *}. */
    private static <S> SuggestionProvider<S> words(final List<String> first, final SuggestionProvider<S> onlinePlayers) {
        return (ctx, builder) -> {
            String typed = builder.getRemaining();
            int space = typed.indexOf(' ');
            if (space < 0) {
                String lower = typed.toLowerCase(Locale.ROOT);
                for (String word : first) if (word.startsWith(lower)) builder.suggest(word);
                return builder.buildFuture();
            }
            if (typed.indexOf(' ', space + 1) >= 0) return builder.buildFuture();
            com.mojang.brigadier.suggestion.SuggestionsBuilder second = builder.createOffset(builder.getStart() + space + 1);
            if ("*".startsWith(typed.substring(space + 1))) second.suggest("*");
            return onlinePlayers.getSuggestions(ctx, second);
        };
    }

    private static String[] split(String raw) {
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+");
    }

    // -- /ptime -----------------------------------------------------------------------------------

    private static <S, P> int time(NativePlatform<S, P> platform, S source, String[] args) {
        if (args.length > 2) return usage(platform, source, "/ptime [list|reset|<time|@time>] [player|*]");
        if (args.length == 0) {
            P self = platform.playerOrNull(source);
            if (self == null) return listTime(platform, source);
            return timeStatus(platform, source, self);
        }
        String first = args[0].toLowerCase(Locale.ROOT);
        String target = args.length == 2 ? args[1] : null;
        if (first.equals("list") || first.equals("get") || first.equals("show")) {
            if (target == null && platform.playerOrNull(source) != null && !first.equals("list")) {
                return timeStatus(platform, source, platform.playerOrNull(source));
            }
            if (target == null || target.equals("*")) return listTime(platform, source);
            P player = resolvePlayer(platform, source, target);
            return player == null ? 0 : timeStatus(platform, source, player);
        }
        List<P> targets = targets(platform, source, target);
        if (targets == null) return 0;
        if (first.equals("reset")) {
            for (P player : targets) {
                if (!platform.setPlayerTime(player, null, true)) return unsupported(platform, source);
            }
            report(platform, source, target, targets, "{prefix} &aReset player time to match the world for &f{count} &aplayer(s).",
                    "utility.ptime.reset-all", "utility.ptime.reset-other", "{prefix} &aReset &f{player}&a's time to match the world.",
                    "utility.ptime.reset-self", "{prefix} &aYour time has been reset to match the world.", null);
            return targets.size();
        }
        boolean fixed = first.startsWith("@");
        OptionalLong parsed = DayTimes.parseTimeTicks(fixed ? first.substring(1) : first);
        if (!parsed.isPresent()) return usage(platform, source, "/ptime [list|reset|<time|@time>] [player|*]");
        long ticks = Math.floorMod(parsed.getAsLong(), DayTimes.DAY_TICKS);
        for (P player : targets) {
            Long world = platform.worldDayTime(player);
            if (world == null) return unsupported(platform, source);
            long value = fixed ? ticks : Math.floorMod(ticks - Math.floorMod(world, DayTimes.DAY_TICKS), DayTimes.DAY_TICKS);
            if (!platform.setPlayerTime(player, value, !fixed)) return unsupported(platform, source);
        }
        String formatted = DayTimes.formatTime(ticks);
        if (fixed) {
            report(platform, source, target, targets, "{prefix} &aFixed player time at &f{time} &afor &f{count} &aplayer(s).",
                    "utility.ptime.set-fixed-all", "utility.ptime.set-fixed-other", "{prefix} &aFixed &f{player}&a's time at &f{time}&a.",
                    "utility.ptime.set-fixed-self", "{prefix} &aYour time has been fixed at &f{time}&a.", formatted);
        } else {
            report(platform, source, target, targets, "{prefix} &aSet player time to &f{time} &afor &f{count} &aplayer(s).",
                    "utility.ptime.set-all", "utility.ptime.set-other", "{prefix} &aSet &f{player}&a's time to &f{time}&a.",
                    "utility.ptime.set-self", "{prefix} &aYour time has been set to &f{time}&a.", formatted);
        }
        return targets.size();
    }

    private static <S, P> int listTime(NativePlatform<S, P> platform, S source) {
        List<P> online = new ArrayList<P>(platform.onlinePlayers(source));
        if (online.isEmpty()) {
            say(platform, source, "utility.ptime.list-empty", "{prefix} &7No players are online.");
            return 0;
        }
        for (P player : online) timeStatus(platform, source, player);
        return online.size();
    }

    private static <S, P> int timeStatus(NativePlatform<S, P> platform, S source, P player) {
        Long world = platform.worldDayTime(player);
        if (world == null) return unsupported(platform, source);
        long[] own = platform.playerTime(player);
        String name = platform.name(player);
        if (own != null && own[1] == 0L) {
            say(platform, source, "utility.ptime.status-fixed", "{prefix} &f{player}&7's time is fixed at &e{time}&7.",
                    "{player}", name, "{time}", DayTimes.formatTime(own[0]));
        } else if (own != null && Math.floorMod(own[0], DayTimes.DAY_TICKS) != 0L) {
            say(platform, source, "utility.ptime.status-relative", "{prefix} &f{player}&7's time is set to &e{time} &7(moving).",
                    "{player}", name, "{time}", DayTimes.formatTime(world + own[0]));
        } else {
            say(platform, source, "utility.ptime.status-normal", "{prefix} &f{player}&7's time is synced with the world (&e{time}&7).",
                    "{player}", name, "{time}", DayTimes.formatTime(world));
        }
        return 1;
    }

    // -- /pweather --------------------------------------------------------------------------------

    private static <S, P> int weather(NativePlatform<S, P> platform, S source, String[] args) {
        if (args.length > 2) return usage(platform, source, "/pweather [list|reset|<sun|storm>] [player|*]");
        if (args.length == 0) {
            P self = platform.playerOrNull(source);
            if (self == null) return listWeather(platform, source);
            return weatherStatus(platform, source, self);
        }
        String first = args[0].toLowerCase(Locale.ROOT);
        String target = args.length == 2 ? args[1] : null;
        if (first.equals("list") || first.equals("get") || first.equals("show")) {
            if (target == null || target.equals("*")) return listWeather(platform, source);
            P player = resolvePlayer(platform, source, target);
            return player == null ? 0 : weatherStatus(platform, source, player);
        }
        Boolean storm;
        if (first.equals("reset")) storm = null;
        else if (first.equals("sun") || first.equals("clear") || first.equals("sunny")) storm = Boolean.FALSE;
        else if (first.equals("storm") || first.equals("rain") || first.equals("downfall")) storm = Boolean.TRUE;
        else return usage(platform, source, "/pweather [list|reset|<sun|storm>] [player|*]");
        List<P> targets = targets(platform, source, target);
        if (targets == null) return 0;
        for (P player : targets) {
            if (!platform.setPlayerWeather(player, storm)) return unsupported(platform, source);
        }
        if (storm == null) {
            report(platform, source, target, targets, "{prefix} &aReset player weather to match the world for &f{count} &aplayer(s).",
                    "utility.pweather.reset-all", "utility.pweather.reset-other", "{prefix} &aReset &f{player}&a's weather to match the world.",
                    "utility.pweather.reset-self", "{prefix} &aYour weather has been reset to match the world.", null);
        } else if (storm) {
            report(platform, source, target, targets, "{prefix} &aSet player weather to &fstorm &afor &f{count} &aplayer(s).",
                    "utility.pweather.set-storm-all", "utility.pweather.set-storm-other", "{prefix} &aSet &f{player}&a's weather to &fstorm&a.",
                    "utility.pweather.set-storm-self", "{prefix} &aYour weather has been set to &fstorm&a.", null);
        } else {
            report(platform, source, target, targets, "{prefix} &aSet player weather to &fclear &afor &f{count} &aplayer(s).",
                    "utility.pweather.set-clear-all", "utility.pweather.set-clear-other", "{prefix} &aSet &f{player}&a's weather to &fclear&a.",
                    "utility.pweather.set-clear-self", "{prefix} &aYour weather has been set to &fclear&a.", null);
        }
        return targets.size();
    }

    private static <S, P> int listWeather(NativePlatform<S, P> platform, S source) {
        List<P> online = new ArrayList<P>(platform.onlinePlayers(source));
        if (online.isEmpty()) {
            say(platform, source, "utility.pweather.list-empty", "{prefix} &7No players are online.");
            return 0;
        }
        for (P player : online) weatherStatus(platform, source, player);
        return online.size();
    }

    private static <S, P> int weatherStatus(NativePlatform<S, P> platform, S source, P player) {
        Boolean storm = platform.playerWeather(player);
        String name = platform.name(player);
        if (storm == null) {
            say(platform, source, "utility.pweather.status-normal", "{prefix} &f{player}&7's weather is synced with the world.",
                    "{player}", name);
        } else if (storm) {
            say(platform, source, "utility.pweather.status-storm", "{prefix} &f{player}&7's weather is set to &estorm&7.", "{player}", name);
        } else {
            say(platform, source, "utility.pweather.status-clear", "{prefix} &f{player}&7's weather is set to &eclear&7.", "{player}", name);
        }
        return 1;
    }

    // -- helpers ----------------------------------------------------------------------------------

    /** The sender, one player, or everyone online for {@code *}; null when the player is not found. */
    private static <S, P> List<P> targets(NativePlatform<S, P> platform, S source, String target) {
        List<P> targets = new ArrayList<P>();
        if (target == null) {
            P self = requirePlayer(platform, source);
            if (self == null) return null;
            targets.add(self);
        } else if (target.equals("*")) {
            targets.addAll(platform.onlinePlayers(source));
        } else {
            P player = resolvePlayer(platform, source, target);
            if (player == null) return null;
            targets.add(player);
        }
        return targets;
    }

    /** Tells the sender (and a single other target) what changed, in Paper's self, other and all wording. */
    private static <S, P> void report(NativePlatform<S, P> platform, S source, String target, List<P> targets,
                                      String allFallback, String allKey, String otherKey, String otherFallback,
                                      String selfKey, String selfFallback, String time) {
        String shown = time == null ? "" : time;
        if ("*".equals(target)) {
            say(platform, source, allKey, allFallback, "{count}", Integer.toString(targets.size()), "{time}", shown);
            return;
        }
        P player = targets.get(0);
        P sender = platform.playerOrNull(source);
        if (sender != null && platform.id(sender).equals(platform.id(player))) {
            say(platform, source, selfKey, selfFallback, "{time}", shown);
        } else {
            say(platform, source, otherKey, otherFallback, "{player}", platform.name(player), "{time}", shown);
            tell(platform, source, player, selfKey, selfFallback, "{time}", shown);
        }
    }

    private static <S, P> int usage(NativePlatform<S, P> platform, S source, String usage) {
        say(platform, source, "error.invalid-args", "{prefix} &cUsage: &f{usage}", "{usage}", usage);
        return 0;
    }

    private static <S, P> int unsupported(NativePlatform<S, P> platform, S source) {
        say(platform, source, "error.unsupported-version", "{prefix} &cThat is not available on this server's Minecraft version.");
        return 0;
    }
}
