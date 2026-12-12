package codes.castled.allium.voting;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The voting service: reads config.yml, sites.yml and rewards.yml from the addon's folder, runs the
 * Votifier listener and the vote page, counts votes, hands out rewards and sends the delayed
 * broadcast. Each platform builds one with its {@link VotePlatform}, calls {@link #start}, forwards
 * joins to {@link #joined}, and renders the command replies from {@link #status} and friends.
 */
public final class VoteService {
    /** Files written into the addon folder on first start, from the JAR's {@code voting/} folder. */
    static final List<String> DEFAULT_FILES = List.of("config.yml", "sites.yml", "rewards.yml",
            "web/index.html", "web/portal.css", "web/portal.js");

    /** What a vote looked like once counted, for listeners such as Paper's event. */
    public record Counted(Vote vote, VotePlatform.Voter player, VoteSite site, VoteStore.PlayerRecord record) {
    }

    /** One site's state for one player: when they may vote there again (0 = now). */
    public record SiteStatus(VoteSite site, long nextEligible) {
        public boolean ready() {
            return nextEligible == 0;
        }
    }

    /** The settings in config.yml. */
    public record Config(boolean enabled, ZoneId zone, boolean votifier, String host, int port, boolean protocolV1,
                         Map<String, String> tokens, boolean debug, boolean queueOffline, long pendingDelaySeconds,
                         boolean remindOnJoin, int topSize, DelayedBroadcast.Settings delayed, VotePortal.Settings web,
                         VoteSettings messages) {
        static Config read(VoteSettings file, Consumer<String> warn) {
            ZoneId zone;
            String zoneName = file.string("time-zone", "");
            try {
                zone = zoneName.isBlank() ? ZoneId.systemDefault() : ZoneId.of(zoneName.trim());
            } catch (RuntimeException bad) {
                warn.accept("config.yml: time-zone '" + zoneName + "' is not a time zone; using the server's.");
                zone = ZoneId.systemDefault();
            }
            Map<String, String> tokens = new LinkedHashMap<>();
            VoteSettings tokenSection = file.section(file.contains("votifier.tokens") ? "votifier.tokens" : "tokens");
            for (String service : tokenSection.keys()) tokens.put(service, tokenSection.string(service, ""));
            String offline = file.string("rewards.when-offline", "queue").trim().toLowerCase(Locale.ROOT);
            if (!offline.equals("queue") && !offline.equals("run")) {
                warn.accept("config.yml: rewards.when-offline must be queue or run; using queue.");
                offline = "queue";
            }
            return new Config(file.bool("enabled", false), zone, file.bool("votifier.enabled", file.bool("listener-enabled", true)),
                    file.string("votifier.host", file.string("host", "0.0.0.0")), file.integer("votifier.port", file.integer("port", 8192)),
                    file.bool("votifier.protocol-v1", !file.bool("disable-v1-protocol", false)), tokens, file.bool("votifier.debug", file.bool("debug", false)),
                    offline.equals("queue"), Math.max(0, file.longValue("join.give-pending-after-seconds", 3)),
                    file.bool("join.remind", true), Math.max(1, Math.min(100, file.integer("top.size", 10))),
                    DelayedBroadcast.Settings.read(file.section(file.contains("delayed-broadcast") ? "delayed-broadcast" : "DelayedBroadcast")),
                    VotePortal.Settings.read(file.section("web")), file.section("messages"));
        }
    }

    private static final Pattern EMPTY_DEFAULT_TOKEN = Pattern.compile("^(\\s+default:)\\s*(''|\"\")?\\s*$");

    private final VotePlatform platform;
    private final List<Consumer<Counted>> listeners = new CopyOnWriteArrayList<>();
    private final Random random = new Random();
    private volatile Config config;
    private volatile VoteSites sites;
    private volatile VoteRewards rewards;
    private volatile VoteStore store;
    private volatile VotifierKeys keys;
    private volatile VotifierServer votifier;
    private volatile VotePortal portal;
    private volatile DelayedBroadcast delayed;
    private ScheduledExecutorService timer;

    public VoteService(VotePlatform platform) {
        this.platform = platform;
    }

    /** Called for every counted vote that is not a duplicate, on the server thread. */
    public void onVote(Consumer<Counted> listener) {
        listeners.add(listener);
    }

    public synchronized void start() {
        Path folder = platform.dataFolder();
        try {
            importLegacyFiles(folder);
            writeDefaults(folder);
            config = Config.read(platform.readYaml(folder.resolve("config.yml")), platform::warn);
        } catch (IOException failed) {
            platform.warn("Could not read Voting's config.yml: " + failed.getMessage());
            config = null;
            return;
        }
        if (!config.enabled()) {
            platform.info("Voting is off. Set enabled: true in plugins/Allium/addons/Voting/config.yml and reload to start it.");
            return;
        }
        timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "Allium-Voting");
            thread.setDaemon(true);
            return thread;
        });
        try {
            sites = VoteSites.read(platform.readYaml(folder.resolve("sites.yml")), platform::warn);
            rewards = VoteRewards.read(platform.readYaml(folder.resolve("rewards.yml")), platform::warn);
            store = new VoteStore(folder.resolve("data"), config.zone(), platform::warn);
        } catch (IOException failed) {
            platform.warn("Voting did not start: " + failed.getMessage());
            stopTimer();
            return;
        }
        delayed = new DelayedBroadcast(config.delayed(), timer, text -> platform.onServer(() -> platform.broadcast(text)));
        if (config.votifier()) startVotifier(folder);
        if (config.web().enabled()) {
            portal = new VotePortal(config.web(), this, folder.resolve("web"), platform::warn);
            try {
                portal.start();
                platform.info("Vote page listening on " + config.web().bind() + ":" + portal.boundPort()
                        + (config.web().publicUrl().isBlank() ? "; set web.public-url so /vote can link to it." : "; players open " + config.web().publicUrl() + "."));
            } catch (IOException | IllegalArgumentException failed) {
                platform.warn("Could not open the vote page on port " + config.web().port() + ": " + failed.getMessage());
                portal = null;
            }
        }
        platform.info("Voting is on: " + sites.enabled().size() + " site(s), " + store.size() + " player record(s).");
    }

    private void startVotifier(Path folder) {
        Map<String, String> tokens = new LinkedHashMap<>(config.tokens());
        Path nuVotifier = nuVotifierFolder(folder);
        if (tokens.getOrDefault("default", "").isBlank()) {
            String token = importedToken(nuVotifier);
            boolean imported = token != null;
            if (token == null) token = VotifierKeys.newToken();
            tokens.put("default", token);
            if (fillDefaultToken(folder.resolve("config.yml"), token)) {
                platform.info((imported ? "Copied NuVotifier's default token" : "Generated a Votifier token")
                        + " into config.yml (votifier.tokens.default). Give it to server lists that use protocol v2.");
            } else {
                platform.warn("Set votifier.tokens.default in Voting/config.yml to persist the v2 token across restarts.");
            }
        }
        try {
            keys = VotifierKeys.load(folder.resolve("keys"), nuVotifier == null ? null : nuVotifier.resolve("rsa"), tokens, platform::info);
            votifier = new VotifierServer(config.host(), config.port(), config.protocolV1(), keys, this::accept, platform::warn, config.debug());
            votifier.start();
            platform.info("Votifier listening on " + config.host() + ":" + votifier.boundPort() + ".");
        } catch (Exception failed) {
            platform.warn("Could not start Votifier on port " + config.port() + ": " + failed.getMessage()
                    + (failed instanceof java.net.BindException ? " (is NuVotifier or another plugin using it?)" : ""));
            votifier = null;
        }
    }

    /**
     * NuVotifier's folder beside the addon's: {@code plugins/Votifier} on Bukkit servers,
     * {@code config/nuvotifier} on Fabric and NeoForge. Null when neither exists.
     */
    static Path nuVotifierFolder(Path votingFolder) {
        Path addons = votingFolder.toAbsolutePath().normalize().getParent();
        Path allium = addons == null ? null : addons.getParent();
        Path plugins = allium == null ? null : allium.getParent();
        if (plugins == null) return null;
        if (Files.isDirectory(plugins.resolve("Votifier"))) return plugins.resolve("Votifier");
        Path root = plugins.getParent();
        Path modded = root == null ? null : root.resolve("config").resolve("nuvotifier");
        return modded != null && Files.isDirectory(modded) ? modded : null;
    }

    private String importedToken(Path nuVotifier) {
        if (nuVotifier == null) return null;
        Path file = nuVotifier.resolve("config.yml");
        if (!Files.isRegularFile(file)) file = nuVotifier.resolve("config.toml");
        if (!Files.isRegularFile(file) || !file.toString().endsWith(".yml")) return null;
        try {
            String token = platform.readYaml(file).string("tokens.default", "");
            return token.isBlank() ? null : token.trim();
        } catch (IOException unreadable) {
            return null;
        }
    }

    /** Writes the token over the bundled {@code default: ''} under {@code votifier.tokens}, keeping the file's comments. */
    static boolean fillDefaultToken(Path configFile, String token) {
        try {
            String text = Files.readString(configFile, StandardCharsets.UTF_8);
            String[] lines = text.split("\n", -1);
            int tokensIndent = -1;
            int target = -1;
            for (int i = 0; i < lines.length && target < 0; i++) {
                String line = lines[i];
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                int indent = line.length() - line.stripLeading().length();
                if (tokensIndent < 0) {
                    if (trimmed.equals("tokens:")) tokensIndent = indent;
                } else if (indent <= tokensIndent) {
                    return false;
                } else if (EMPTY_DEFAULT_TOKEN.matcher(line).matches()) {
                    target = i;
                }
            }
            if (target < 0) return false;
            Matcher matcher = EMPTY_DEFAULT_TOKEN.matcher(lines[target]);
            if (!matcher.matches()) return false;
            lines[target] = matcher.group(1) + " '" + token + "'";
            String updated = String.join("\n", lines);
            Path temp = configFile.resolveSibling("config.yml.tmp");
            Files.writeString(temp, updated, StandardCharsets.UTF_8);
            Files.move(temp, configFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException failed) {
            return false;
        }
    }

    // Only the original settings and key pair are portable. Leave the old web assets and
    // database untouched. A partially configured destination always takes precedence.
    static void importLegacyFiles(Path folder) throws IOException {
        Path addons = folder.toAbsolutePath().normalize().getParent();
        if (addons == null || addons.getParent() == null || Files.exists(folder.resolve("config.yml"))) return;
        Path old = addons.getParent().resolve("voting");
        if (!Files.isRegularFile(old.resolve("config.yml"))) return;
        for (String name : List.of("sites.yml", "rewards.yml", "keys/public.key", "keys/private.key", "config.yml")) {
            Path source = old.resolve(name);
            Path target = folder.resolve(name);
            if (!Files.isRegularFile(source) || Files.exists(target)) continue;
            Files.createDirectories(target.getParent());
            Files.copy(source, target, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
        }
    }

    private void writeDefaults(Path folder) throws IOException {
        Files.createDirectories(folder);
        for (String name : DEFAULT_FILES) {
            Path target = folder.resolve(name);
            if (Files.exists(target)) continue;
            try (InputStream in = platform.resource("voting/" + name)) {
                if (in == null) continue;
                Files.createDirectories(target.getParent());
                Files.copy(in, target);
            }
        }
    }

    /** From the Votifier thread: counts the vote and hands out its rewards. False refuses it. */
    boolean accept(Vote vote, int protocol, String remote) {
        VoteSites currentSites = sites;
        VoteStore currentStore = store;
        if (currentSites == null || currentStore == null || !vote.validUsername() || vote.serviceName().isBlank()) return false;
        if (!currentSites.accepts(vote.serviceName())) {
            platform.warn("Refused a vote for " + vote.username() + " from '" + vote.serviceName() + "', which is not in sites.yml"
                    + " (add it to a site's services, or set unknown-services: accept).");
            return false;
        }
        VoteSite site = currentSites.byService(vote.serviceName());
        VotePlatform.Voter known = platform.known(vote.username());
        VotePlatform.Voter player = known != null ? known : new VotePlatform.Voter(null, vote.username());
        long now = System.currentTimeMillis();
        String siteKey = site != null ? site.id() : vote.serviceName().toLowerCase(Locale.ROOT);
        VoteStore.Counted counted = currentStore.count(player.id(), player.name(), siteKey, now, vote.serviceName(), remote);
        if (config.debug() || !counted.duplicate()) {
            platform.info("Vote from " + (site != null ? site.name() : vote.serviceName()) + " for " + player.name()
                    + (counted.duplicate() ? " (repeat within a minute; ignored)" : " (total " + counted.after().total + ")") + ".");
        }
        if (counted.duplicate()) return true;
        boolean allDone = rewards.hasAllSitesReward() && allSitesDone(counted.after(), now, siteKey);
        List<VoteRewards.Action> actions = new ArrayList<>();
        for (VoteRewards.Action action : rewards.earned(site != null ? site.id() : null, counted, allDone, random)) {
            actions.add(action.withText(fill(action.text(), player.name(), site, vote.serviceName(), counted.after())));
        }
        UUID id = player.id();
        // Queue offline rewards before acknowledging the packet. A reload can otherwise stop
        // the writer between counting the vote and the next main-thread task.
        if (id == null) actions.removeIf(action -> {
            if (action.kind() == VoteRewards.Kind.BROADCAST
                    || action.kind() == VoteRewards.Kind.CONSOLE && !config.queueOffline()) return false;
            if (action.kind() != VoteRewards.Kind.SOUND) keep(null, player.name(), action);
            return true;
        });
        platform.onServer(() -> {
            if (store != currentStore) return;
            for (VoteRewards.Action action : actions) deliver(id, player.name(), action);
            Counted event = new Counted(vote, player, site, counted.after());
            for (Consumer<Counted> listener : listeners) {
                try {
                    listener.accept(event);
                } catch (RuntimeException failed) {
                    platform.warn("A vote listener failed: " + failed);
                }
            }
        });
        DelayedBroadcast summary = delayed;
        if (summary != null) summary.voted(player.name());
        VotePortal page = portal;
        if (page != null) page.voted(player.name(), site != null ? site.id() : siteKey);
        return true;
    }

    /** Whether the vote just counted completed every enabled site (each voted within its cooldown). */
    private boolean allSitesDone(VoteStore.PlayerRecord record, long now, String justVoted) {
        List<VoteSite> enabled = sites.enabled();
        if (enabled.isEmpty() || enabled.stream().noneMatch(s -> s.id().equals(justVoted))) return false;
        for (VoteSite site : enabled) {
            Long last = record.siteLast.get(site.id());
            if (last == null || site.available(last, now)) return false;
        }
        return true;
    }

    static String fill(String text, String name, VoteSite site, String service, VoteStore.PlayerRecord record) {
        return text.replace("%player%", name)
                .replace("%site%", site != null ? site.name() : service)
                .replace("%service%", service)
                .replace("%total%", String.valueOf(record.total))
                .replace("%month%", String.valueOf(record.month))
                .replace("%week%", String.valueOf(record.week))
                .replace("%day%", String.valueOf(record.day))
                .replace("%streak%", String.valueOf(record.streak))
                .replace("%best_streak%", String.valueOf(record.bestStreak));
    }

    /** Server thread: runs an action now, or keeps it for the player's next login. */
    private void deliver(UUID id, String name, VoteRewards.Action action) {
        boolean online = id != null && platform.isOnline(id);
        switch (action.kind()) {
            case BROADCAST -> platform.broadcast(id == null ? action.text() : platform.placeholders(id, action.text()));
            case CONSOLE -> {
                if (online || !config.queueOffline()) platform.console(online ? platform.placeholders(id, action.text()) : action.text());
                else keep(id, name, action);
            }
            case PLAYER, MESSAGE -> {
                if (online) run(id, action);
                else keep(id, name, action);
            }
            case SOUND -> {
                if (online) platform.sound(id, action.text());
            }
        }
    }

    private void keep(UUID id, String name, VoteRewards.Action action) {
        store.queue(id, name, new VoteStore.Pending(action.kind().name(), action.text(), System.currentTimeMillis()));
    }

    private void run(UUID id, VoteRewards.Action action) {
        String text = platform.placeholders(id, action.text());
        switch (action.kind()) {
            case CONSOLE -> platform.console(text);
            case PLAYER -> platform.asPlayer(id, text);
            case MESSAGE -> platform.message(id, text);
            case BROADCAST -> platform.broadcast(text);
            case SOUND -> platform.sound(id, text);
        }
    }

    /** Server thread: a player joined. Gives them what waited and, if set, reminds them to vote. */
    public void joined(UUID id, String name) {
        VoteStore currentStore = store;
        if (currentStore == null || timer == null) return;
        currentStore.joined(id, name);
        long delay = config.pendingDelaySeconds();
        timer.schedule(() -> platform.onServer(() -> {
            if (store != currentStore || !platform.isOnline(id)) return;
            List<VoteStore.Pending> pending = currentStore.takePending(id, name);
            for (VoteStore.Pending item : pending) {
                VoteRewards.Kind kind;
                try {
                    kind = VoteRewards.Kind.valueOf(item.kind);
                } catch (RuntimeException unknown) {
                    continue;
                }
                run(id, new VoteRewards.Action(kind, item.text));
            }
            if (!pending.isEmpty()) platform.message(id, message("pending-given", "{prefix}&aYou received the rewards from votes cast while you were away."));
            if (config.remindOnJoin()) {
                long ready = status(id, name).stream().filter(SiteStatus::ready).count();
                if (ready > 0) {
                    platform.message(id, message("join-reminder", "{prefix}&eYou can vote on &6{ready} &esite(s) today. &6/vote")
                            .replace("{ready}", String.valueOf(ready)));
                }
            }
        }), delay, TimeUnit.SECONDS);
    }

    /** Each enabled site and when the player may vote there next. */
    public List<SiteStatus> status(UUID id, String name) {
        VoteSites currentSites = sites;
        if (currentSites == null) return List.of();
        long now = System.currentTimeMillis();
        VoteStore.PlayerRecord record = store == null ? null : store.get(id, name, now);
        List<SiteStatus> out = new ArrayList<>();
        for (VoteSite site : currentSites.enabled()) {
            Long last = record == null ? null : record.siteLast.get(site.id());
            out.add(new SiteStatus(site, last == null ? 0 : site.nextEligible(last, now)));
        }
        return out;
    }

    /** The player's record as of now, or null if they never voted. */
    public VoteStore.PlayerRecord record(UUID id, String name) {
        VoteStore currentStore = store;
        return currentStore == null ? null : currentStore.get(id, name, System.currentTimeMillis());
    }

    public List<VoteStore.PlayerRecord> top(VoteStore.Period period) {
        VoteStore currentStore = store;
        return currentStore == null ? List.of() : currentStore.top(period, config.topSize(), System.currentTimeMillis());
    }

    /** A one-time link to the player's vote page, or null when the page is off or has no public URL. */
    public String pageLink(UUID id, String name) {
        VotePortal page = portal;
        return page == null ? null : page.linkFor(id, name);
    }

    /** The page's public address without a login, or null. */
    public String pageUrl() {
        VotePortal page = portal;
        return page == null || config.web().publicUrl().isBlank() ? null : config.web().publicUrl();
    }

    /** {@code /votes test}: counts a vote as if {@code site} had sent it. False when voting is off or the site is unknown. */
    public boolean test(String name, String siteId) {
        VoteSites currentSites = sites;
        if (currentSites == null) return false;
        VoteSite site = siteId == null ? (currentSites.enabled().isEmpty() ? null : currentSites.enabled().get(0)) : currentSites.byId(siteId);
        if (site == null || !site.enabled()) return false;
        String service = site.services().get(0);
        return accept(new Vote(service, name, "127.0.0.1", null), 0, "test");
    }

    public synchronized void stop() {
        if (votifier != null) votifier.stop();
        votifier = null;
        keys = null;
        DelayedBroadcast summary = delayed;
        if (summary != null) summary.flush();
        delayed = null;
        if (portal != null) portal.stop();
        portal = null;
        if (store != null) store.close();
        store = null;
        sites = null;
        rewards = null;
        stopTimer();
    }

    private void stopTimer() {
        if (timer != null) timer.shutdownNow();
        timer = null;
    }

    public synchronized void reload() {
        stop();
        start();
    }

    public boolean running() {
        return store != null;
    }

    public Config config() {
        return config;
    }

    public VoteSites sites() {
        return sites;
    }

    /** {@code messages.<key>} from config.yml with {@code {prefix}} filled, or the fallback. */
    public String message(String key, String fallback) {
        Config current = config;
        String prefix = current == null ? "&8[&6Vote&8] " : current.messages().string("prefix", "&8[&6Vote&8] ");
        String text = current == null ? fallback : current.messages().string(key, fallback);
        return text.replace("{prefix}", prefix);
    }

    /** {@code text} with {@code {prefix}} filled from messages.prefix. */
    public String prefixed(String text) {
        Config current = config;
        return text.replace("{prefix}", current == null ? "&8[&6Vote&8] " : current.messages().string("prefix", "&8[&6Vote&8] "));
    }

    /** {@code 3h 05m} or {@code 12m 40s}. */
    public static String duration(long millis) {
        long seconds = Math.max(0, millis / 1000);
        long hours = seconds / 3600, minutes = seconds % 3600 / 60;
        if (hours > 0) return hours + "h " + String.format(Locale.ROOT, "%02dm", minutes);
        return minutes + "m " + String.format(Locale.ROOT, "%02ds", seconds % 60);
    }

    public int waitingBroadcasts() {
        DelayedBroadcast summary = delayed;
        return summary == null ? 0 : summary.waitingCount();
    }

    public String publicKey() {
        VotifierKeys current = keys;
        return current == null ? null : current.publicKeyText();
    }

    public int votifierPort() {
        VotifierServer current = votifier;
        return current == null ? -1 : current.boundPort();
    }

    VotePlatform platform() {
        return platform;
    }
}
