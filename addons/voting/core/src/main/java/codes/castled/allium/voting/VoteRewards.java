package codes.castled.allium.voting;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * rewards.yml: what a vote earns. Each reward is a list of actions, one per line, tagged the way
 * Allium's other action lists are: {@code [console] give %player% diamond} (the default when a line
 * has no tag), {@code [player] spawn}, {@code [message] Thanks!}, {@code [broadcast] ...} and
 * {@code [sound] entity.player.levelup}. The pre-recode keys {@code commands}, {@code messages},
 * {@code broadcast} and {@code sound} still read.
 */
public final class VoteRewards {
    /** One thing a reward does. */
    public record Action(Kind kind, String text) {
        public Action withText(String replaced) {
            return new Action(kind, replaced);
        }
    }

    public enum Kind {
        CONSOLE, PLAYER, MESSAGE, BROADCAST, SOUND;

        static Kind ofTag(String tag) {
            return switch (tag.toLowerCase(Locale.ROOT)) {
                case "console", "cmd", "command" -> CONSOLE;
                case "player", "chat" -> PLAYER;
                case "message", "msg", "tell" -> MESSAGE;
                case "broadcast", "bc" -> BROADCAST;
                case "sound" -> SOUND;
                default -> null;
            };
        }
    }

    /** A reward: its actions, and chances at extra ones. */
    record Bundle(List<Action> actions, TreeMap<Integer, List<Action>> lucky, boolean onlyOneLucky) {
        static final Bundle NONE = new Bundle(List.of(), new TreeMap<>(), true);

        boolean empty() {
            return actions.isEmpty() && lucky.isEmpty();
        }
    }

    private final Bundle everyVote;
    private final Map<String, Bundle> sites;
    private final Bundle allSites;
    private final Bundle firstToday;
    private final TreeMap<Integer, Bundle> milestones;
    private final TreeMap<Integer, Bundle> streaks;

    private VoteRewards(Bundle everyVote, Map<String, Bundle> sites, Bundle allSites, Bundle firstToday,
                        TreeMap<Integer, Bundle> milestones, TreeMap<Integer, Bundle> streaks) {
        this.everyVote = everyVote;
        this.sites = sites;
        this.allSites = allSites;
        this.firstToday = firstToday;
        this.milestones = milestones;
        this.streaks = streaks;
    }

    public static VoteRewards read(VoteSettings file, Consumer<String> warn) {
        Bundle every = bundle(file.contains("every-vote") ? file.section("every-vote") : file.section("every-site-reward"),
                "every-vote", warn);
        Map<String, Bundle> sites = new java.util.LinkedHashMap<>();
        VoteSettings siteSection = file.section("sites");
        for (String key : siteSection.keys()) sites.put(key.toLowerCase(Locale.ROOT), bundle(siteSection.section(key), "sites." + key, warn));
        return new VoteRewards(every, Collections.unmodifiableMap(sites), bundle(file.section("all-sites"), "all-sites", warn),
                bundle(file.section("first-vote-of-day"), "first-vote-of-day", warn),
                numbered(file.section("milestones"), "milestones", warn), numbered(file.section("streaks"), "streaks", warn));
    }

    private static TreeMap<Integer, Bundle> numbered(VoteSettings section, String where, Consumer<String> warn) {
        TreeMap<Integer, Bundle> out = new TreeMap<>();
        for (String key : section.keys()) {
            try {
                out.put(Integer.parseInt(key.trim()), bundle(section.section(key), where + "." + key, warn));
            } catch (NumberFormatException bad) {
                warn.accept("rewards.yml: " + where + "." + key + " is not a number.");
            }
        }
        return out;
    }

    static Bundle bundle(VoteSettings section, String where, Consumer<String> warn) {
        if (section.isEmpty()) return Bundle.NONE;
        List<Action> actions = actions(section, where, warn);
        TreeMap<Integer, List<Action>> lucky = new TreeMap<>();
        VoteSettings luckySection = section.section("lucky");
        for (String key : luckySection.keys()) {
            int chance;
            try {
                chance = Integer.parseInt(key.trim());
            } catch (NumberFormatException bad) {
                warn.accept("rewards.yml: " + where + ".lucky." + key + " must be a number (1 in that many votes).");
                continue;
            }
            if (chance < 1) {
                warn.accept("rewards.yml: " + where + ".lucky." + key + " must be 1 or more.");
                continue;
            }
            lucky.put(chance, actions(luckySection.section(key), where + ".lucky." + key, warn));
        }
        return new Bundle(actions, lucky, section.bool("only-one-lucky", true));
    }

    private static List<Action> actions(VoteSettings section, String where, Consumer<String> warn) {
        List<Action> out = new ArrayList<>();
        for (String line : section.strings("actions")) {
            Action action = parse(line);
            if (action == null) warn.accept("rewards.yml: " + where + " has an action with an unknown tag: " + line);
            else out.add(action);
        }
        for (String command : section.strings("commands")) out.add(new Action(Kind.CONSOLE, strip(command)));
        for (String message : section.strings("messages")) out.add(new Action(Kind.MESSAGE, message));
        String broadcast = section.string("broadcast", "");
        if (!broadcast.isBlank()) out.add(new Action(Kind.BROADCAST, broadcast));
        String sound = section.string("sound", "");
        if (!sound.isBlank()) out.add(new Action(Kind.SOUND, sound.trim()));
        return Collections.unmodifiableList(out);
    }

    /** {@code [tag] text}; an untagged line is a console command. Null for an unknown tag. */
    static Action parse(String line) {
        String trimmed = line == null ? "" : line.trim();
        if (trimmed.startsWith("[")) {
            int close = trimmed.indexOf(']');
            if (close > 1) {
                Kind kind = Kind.ofTag(trimmed.substring(1, close).trim());
                if (kind == null) return null;
                String text = trimmed.substring(close + 1).trim();
                return new Action(kind, kind == Kind.CONSOLE || kind == Kind.PLAYER ? strip(text) : text);
            }
        }
        return new Action(Kind.CONSOLE, strip(trimmed));
    }

    private static String strip(String command) {
        String trimmed = command.trim();
        return trimmed.startsWith("/") ? trimmed.substring(1) : trimmed;
    }

    /**
     * Everything one vote earns, placeholders not yet filled: every-vote, the site's own, the first
     * vote of the day, all sites done, a milestone the total just reached and a streak just reached.
     */
    public List<Action> earned(String siteId, VoteStore.Counted counted, boolean allSitesDone, Random random) {
        List<Action> out = new ArrayList<>();
        add(out, everyVote, random);
        if (siteId != null) add(out, sites.getOrDefault(siteId.toLowerCase(Locale.ROOT), Bundle.NONE), random);
        if (counted.firstToday()) add(out, firstToday, random);
        if (allSitesDone) add(out, allSites, random);
        Bundle milestone = milestones.get(counted.after().total);
        if (milestone != null) add(out, milestone, random);
        if (counted.streakGrew()) {
            Bundle streak = streaks.get(counted.after().streak);
            if (streak != null) add(out, streak, random);
        }
        return out;
    }

    private static void add(List<Action> out, Bundle bundle, Random random) {
        out.addAll(bundle.actions());
        for (Map.Entry<Integer, List<Action>> lucky : bundle.lucky().descendingMap().entrySet()) {
            if (lucky.getKey() <= 1 || random.nextInt(lucky.getKey()) == 0) {
                out.addAll(lucky.getValue());
                if (bundle.onlyOneLucky()) break;
            }
        }
    }

    public boolean hasAllSitesReward() {
        return !allSites.empty();
    }
}
