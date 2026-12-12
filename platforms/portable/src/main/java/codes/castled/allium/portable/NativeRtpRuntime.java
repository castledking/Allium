package codes.castled.allium.portable;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * The random teleport of a running native server: {@code /rtp} requests, searches spread over server
 * ticks, cooldowns, money held during a search, portals and the {@code /rtp portal} and
 * {@code /settpr} edits. A try loads at most one chunk, and the server makes at most
 * {@link #ATTEMPTS_PER_TICK} tries a tick for all searches together.
 *
 * <p>Everything here runs on the server thread. The {@link Host} handed to each call is the
 * loader's view of the server at that moment.
 */
public final class NativeRtpRuntime {
    /** How far {@code /rtp portal pos1} and {@code pos2} look for a block. */
    public static final int REACH = 10;
    static final int ATTEMPTS_PER_TICK = 2;
    /** More blocks than this between two ticks is a teleport, which never fires a portal. */
    static final int WALK_LIMIT = 6;

    /** The server as the random teleport sees it. */
    public interface Host<P> {
        UUID id(P player);

        String name(P player);

        Homes.Position position(P player);

        /** The ids of the loaded worlds. */
        Collection<String> worldIds();

        /** The loaded world with this id, or null. */
        NativeRtp.World world(String id);

        /** Moves the player there, recording {@code /back}; false when that failed. */
        boolean teleport(P player, Homes.Position destination);

        /** Operators: no cooldown and no cost, and they may use any location. */
        boolean isStaff(P player);

        /** Whether the player may be sent somewhere now (not jailed or frozen). */
        boolean mayTravel(P player);

        void tell(P player, NativeConfig.Message message);

        NativeConfig config();

        /** The economy, or null when there is none. */
        NativeEconomyBackend economy();

        Path dataDirectory();
    }

    /** Who a command answers: a player or the console. */
    public interface Reply {
        void send(NativeConfig.Message message);
    }

    /** A block of a world: where a player was last tick, or a marked portal corner. */
    public static final class Mark {
        public final String world;
        public final int x, y, z;

        public Mark(String world, int x, int y, int z) {
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        static Mark of(Homes.Position at) {
            return new Mark(at.world, (int) Math.floor(at.x), (int) Math.floor(at.y), (int) Math.floor(at.z));
        }

        boolean sameBlock(Mark other) {
            return x == other.x && y == other.y && z == other.z && world.equals(other.world);
        }

        boolean near(Mark other) {
            return world.equals(other.world) && Math.abs(x - other.x) <= WALK_LIMIT
                    && Math.abs(y - other.y) <= WALK_LIMIT && Math.abs(z - other.z) <= WALK_LIMIT;
        }
    }

    private static final class Search {
        final UUID target;
        final String name;
        final NativeRtp.Resolved where;
        final BigDecimal held;
        /** Who else to tell when it ends: the staff member or console that sent the player. */
        final Reply sender;
        final boolean countsCooldown;
        int attemptsLeft;

        Search(UUID target, String name, NativeRtp.Resolved where, int attempts, BigDecimal held, Reply sender,
               boolean countsCooldown) {
            this.target = target;
            this.name = name;
            this.where = where;
            this.attemptsLeft = attempts;
            this.held = held;
            this.sender = sender;
            this.countsCooldown = countsCooldown;
        }
    }

    private final Random random;
    private final LongSupplier clock;
    private final Map<UUID, Long> lastRtp = new HashMap<UUID, Long>();
    private final Map<UUID, Long> lastPortal = new HashMap<UUID, Long>();
    private final Map<UUID, Mark> lastBlock = new HashMap<UUID, Mark>();
    private final Map<UUID, Mark[]> selections = new HashMap<UUID, Mark[]>();
    private final LinkedHashMap<UUID, Search> searches = new LinkedHashMap<UUID, Search>();
    private NativeRtp.Settings settings;
    private Path loadedFrom;

    public NativeRtpRuntime() {
        this(new Random(), new LongSupplier() {
            @Override
            public long getAsLong() {
                return System.currentTimeMillis();
            }
        });
    }

    NativeRtpRuntime(Random random, LongSupplier clock) {
        this.random = random;
        this.clock = clock;
    }

    // -- Settings -------------------------------------------------------------------------------

    public NativeRtp.Settings settings(Host<?> host) {
        Path directory = host.dataDirectory();
        if (settings == null || !directory.equals(loadedFrom)) reload(directory, host.config().raw());
        return settings;
    }

    /** Re-reads rtp.yml. On a mistake the last good settings stay, and the reason is returned. */
    public String reload(Path dataDirectory, NativeYaml config) {
        loadedFrom = dataDirectory;
        try {
            settings = NativeRtp.Settings.read(NativeYaml.load(ConfigLayout.featureFile(dataDirectory, NativeRtp.FILE)), config);
            return null;
        } catch (IOException failed) {
            if (settings == null) settings = NativeRtp.Settings.read(NativeYaml.empty(), config);
            return NativeRtp.FILE + ": " + failed.getMessage();
        } catch (IllegalArgumentException invalid) {
            if (settings == null) settings = NativeRtp.Settings.read(NativeYaml.empty(), config);
            return NativeRtp.FILE + ": " + invalid.getMessage();
        }
    }

    // -- /rtp -----------------------------------------------------------------------------------

    /**
     * {@code /rtp [location]} for {@code target}. {@code self}: the target asked (the cooldown and the
     * cost apply, unless they are staff); otherwise staff or the console sends them, free.
     * {@code actor} hears refusals and, when not {@code self}, the outcome.
     */
    public <P> boolean request(Host<P> host, P target, String location, Reply actor, boolean self) {
        return start(host, target, location, actor, self, false);
    }

    private <P> boolean start(Host<P> host, P target, String location, Reply actor, boolean self, boolean portal) {
        NativeRtp.Settings current = settings(host);
        NativeConfig cfg = host.config();
        UUID id = host.id(target);
        boolean paying = self && !portal && !host.isStaff(target);
        if (!host.mayTravel(target) || paying && current.perLocationPermission) {
            actor.send(cfg.message("error.no-permission", "{prefix} &cYou don't have permission to do that."));
            return false;
        }
        Collection<String> worlds = host.worldIds();
        NativeRtp.Resolved where = current.resolve(location, host.position(target).world, worlds);
        if (where == null) {
            actor.send(cfg.message("rtp.unknown-location",
                    "{prefix} &cNo random teleport location or world named &f{location}&c.",
                    "{location}", location == null ? current.defaultLocation : location));
            return false;
        }
        if (current.disabled(where.worldId)) {
            NativeRtp.Resolved redirect = location == null && current.disabledWorldRedirect != null
                    ? current.resolve(current.disabledWorldRedirect, host.position(target).world, worlds) : null;
            if (redirect == null || current.disabled(redirect.worldId)) {
                actor.send(cfg.message("rtp.disabled-world", "{prefix} &cRandom teleport is off in &f{world}&c.",
                        "{world}", NativeRtp.label(where.worldId)));
                return false;
            }
            where = redirect;
        }
        if (searches.containsKey(id)) {
            actor.send(cfg.message("rtp.busy", "{prefix} &cAlready looking for a random spot."));
            return false;
        }
        long now = clock.getAsLong();
        if (paying) {
            Long last = lastRtp.get(id);
            long wait = last == null ? 0 : last + current.cooldownSeconds * 1000L - now;
            if (wait > 0) {
                actor.send(cfg.message("error.cooldown-active",
                        "{prefix} &cPlease wait &f{time} &cbefore using this again.", "{time}", seconds(wait)));
                return false;
            }
        }
        BigDecimal held = BigDecimal.ZERO;
        BigDecimal price = paying ? current.costOf(where.area) : BigDecimal.ZERO;
        if (price.signum() > 0) {
            NativeEconomyBackend economy = cfg.isModuleEnabled("economy") ? host.economy() : null;
            if (economy == null) {
                actor.send(cfg.message("rtp.cost-unavailable",
                        "{prefix} &cRandom teleport costs money here, but the economy is unavailable."));
                return false;
            }
            if (economy.takeBalance(id, host.name(target), price) == null) {
                actor.send(cfg.message("rtp.insufficient-funds",
                        "{prefix} &cA random teleport costs &f{price}&c; you cannot afford it.",
                        "{price}", economy.formatMoney(price)));
                return false;
            }
            held = price;
        }
        searches.put(id, new Search(id, host.name(target), where, current.findAttempts, held, self ? null : actor, paying));
        String world = NativeRtp.label(where.worldId);
        host.tell(target, cfg.message("rtp.searching", "{prefix} &7Looking for a safe spot in &f{world}&7...",
                "{world}", world));
        if (!self) {
            actor.send(cfg.message("rtp.sent-other", "{prefix} &aSending &f{player} &ato a random spot in &f{world}&a.",
                    "{player}", host.name(target), "{world}", world));
        }
        return true;
    }

    /** Whether {@code player} is waiting for a spot. */
    public boolean searching(UUID player) {
        return searches.containsKey(player);
    }

    // -- Ticks ----------------------------------------------------------------------------------

    /** One server tick: fires portals players walked into and makes the next tries of the searches. */
    public <P> void tick(Host<P> host, Collection<P> online) {
        if (settings == null && online.isEmpty()) return;
        NativeRtp.Settings current = settings(host);
        Map<UUID, P> byId = new HashMap<UUID, P>();
        for (P player : online) byId.put(host.id(player), player);
        watchPortals(host, current, online);
        lastBlock.keySet().retainAll(byId.keySet());
        if (!searches.isEmpty()) runSearches(host, current, byId);
    }

    private <P> void watchPortals(Host<P> host, NativeRtp.Settings current, Collection<P> online) {
        if (current.portals.isEmpty()) {
            lastBlock.clear();
            return;
        }
        for (P player : online) {
            UUID id = host.id(player);
            Mark now = Mark.of(host.position(player));
            Mark before = lastBlock.put(id, now);
            if (before == null || before.sameBlock(now) || !before.near(now)) continue;
            NativeRtp.Portal portal = current.portalAt(now.world, now.x, now.y, now.z);
            if (portal == null || portal.contains(before.world, before.x, before.y, before.z)) continue;
            enter(host, player, portal, current);
        }
    }

    /** {@code player} stepped into {@code portal}: sends them off unless they used a portal too recently. */
    <P> void enter(final Host<P> host, final P player, NativeRtp.Portal portal, NativeRtp.Settings current) {
        UUID id = host.id(player);
        long now = clock.getAsLong();
        Long last = lastPortal.get(id);
        long wait = last == null ? 0 : last + current.portalCooldownSeconds * 1000L - now;
        if (wait > 0) {
            host.tell(player, host.config().message("rtp.portal.wait",
                    "{prefix} &cWait &f{time} &cbefore using a portal again.", "{time}", seconds(wait)));
            return;
        }
        lastPortal.put(id, now);
        start(host, player, current.destination(portal), new Reply() {
            @Override
            public void send(NativeConfig.Message message) {
                host.tell(player, message);
            }
        }, true, true);
    }

    private <P> void runSearches(Host<P> host, NativeRtp.Settings current, Map<UUID, P> byId) {
        int budget = ATTEMPTS_PER_TICK;
        for (UUID id : new ArrayList<UUID>(searches.keySet())) {
            Search search = searches.get(id);
            if (search == null) continue;
            P player = byId.get(id);
            if (player == null) {
                searches.remove(id);
                refund(host, search);
                continue;
            }
            if (budget <= 0) continue;
            budget--;
            search.attemptsLeft--;
            NativeRtp.World world = host.world(search.where.worldId);
            Homes.Position spot = null;
            if (world != null) {
                try {
                    spot = NativeRtp.attempt(world, search.where.area, current, random);
                } catch (RuntimeException failed) {
                    spot = null;
                }
            }
            searches.remove(id);
            if (spot != null) {
                arrive(host, player, search, spot, current);
            } else if (world == null || search.attemptsLeft <= 0) {
                fail(host, player, search, current);
            } else {
                // To the back of the queue, so every search gets its turn.
                searches.put(id, search);
            }
        }
    }

    private <P> void arrive(Host<P> host, P player, Search search, Homes.Position spot, NativeRtp.Settings current) {
        if (!host.teleport(player, spot)) {
            fail(host, player, search, current);
            return;
        }
        NativeConfig cfg = host.config();
        if (search.countsCooldown) lastRtp.put(search.target, clock.getAsLong());
        if (search.held.signum() > 0) {
            NativeEconomyBackend economy = host.economy();
            host.tell(player, cfg.message("rtp.paid", "{prefix} &aPaid &f{price} &afor the random teleport.",
                    "{price}", economy == null ? search.held.toPlainString() : economy.formatMoney(search.held)));
        }
        host.tell(player, cfg.message("teleport.position-success",
                "{prefix} &aTeleported to &f{x}, {y}, {z}&a in &f{world}&a.",
                "{x}", coordinate(spot.x), "{y}", coordinate(spot.y), "{z}", coordinate(spot.z),
                "{world}", NativeRtp.label(spot.world)));
    }

    private <P> void fail(Host<P> host, P player, Search search, NativeRtp.Settings current) {
        refund(host, search);
        NativeConfig.Message message = host.config().message("rtp.not-found",
                "{prefix} &cNo safe spot was found after &f{attempts} &ctries. Try again.",
                "{attempts}", Integer.toString(current.findAttempts));
        host.tell(player, message);
        if (search.sender != null) search.sender.send(message);
    }

    private <P> void refund(Host<P> host, Search search) {
        if (search.held.signum() <= 0) return;
        NativeEconomyBackend economy = host.economy();
        if (economy != null) economy.addBalance(search.target, search.name, search.held);
    }

    /** {@code player} left: their search ends (money back), and their corners and portal wait are forgotten. */
    public <P> void quit(Host<P> host, UUID player) {
        Search search = searches.remove(player);
        if (search != null) refund(host, search);
        selections.remove(player);
        lastPortal.remove(player);
        lastBlock.remove(player);
    }

    // -- /rtp portal ----------------------------------------------------------------------------

    /**
     * {@code /rtp portal pos1|pos2}: marks the block {@code looked} at ({x, y, z}, or null for the block
     * the player stands in) as a corner. Returns that corner, for the loader to highlight.
     */
    public <P> Mark mark(Host<P> host, P player, boolean first, int[] looked) {
        Homes.Position at = host.position(player);
        Mark corner = looked != null && looked.length == 3 ? new Mark(at.world, looked[0], looked[1], looked[2]) : Mark.of(at);
        UUID id = host.id(player);
        Mark[] pair = selections.get(id);
        if (pair == null) {
            pair = new Mark[2];
            selections.put(id, pair);
        }
        boolean wasReady = pair[0] != null && pair[1] != null;
        pair[first ? 0 : 1] = corner;
        NativeConfig cfg = host.config();
        host.tell(player, cfg.message("rtp.portal.corner", "{prefix} &aPortal corner &f{corner} &aset to &f{x}, {y}, {z}&a.",
                "{corner}", first ? "1" : "2", "{x}", Integer.toString(corner.x), "{y}", Integer.toString(corner.y),
                "{z}", Integer.toString(corner.z)));
        if (!wasReady && pair[0] != null && pair[1] != null) {
            host.tell(player, cfg.message("rtp.portal.ready",
                    "{prefix} &7Both corners are set. Run &f/rtp portal create <name> [location]&7."));
        }
        return corner;
    }

    /** {@code /rtp portal create <name> [location]}: saves the marked box as a portal. */
    public <P> boolean createPortal(Host<P> host, P player, String rawName, String location) {
        NativeConfig cfg = host.config();
        UUID id = host.id(player);
        String name = rawName.toLowerCase(Locale.ROOT);
        Mark[] pair = selections.get(id);
        if (pair == null || pair[0] == null || pair[1] == null || !pair[0].world.equals(pair[1].world)) {
            host.tell(player, cfg.message("rtp.portal.no-selection",
                    "{prefix} &cMark both corners in one world first, with &f/rtp portal pos1 &cand &f/rtp portal pos2&c."));
            return false;
        }
        if (!NativeRtp.validName(name) || location != null && !NativeRtp.validName(location)) {
            host.tell(player, invalid(cfg, "names use letters, digits, '.', '_' and '-'"));
            return false;
        }
        Path file = ConfigLayout.featureFile(host.dataDirectory(), NativeRtp.FILE);
        try {
            List<String> lines = lines(file);
            NativeRtp.Settings fresh = NativeRtp.Settings.read(NativeYaml.parse(lines), cfg.raw());
            if (location != null && fresh.resolve(location, pair[0].world, host.worldIds()) == null) {
                host.tell(player, cfg.message("rtp.unknown-location",
                        "{prefix} &cNo random teleport location or world named &f{location}&c.", "{location}", location));
                return false;
            }
            if (fresh.portals.containsKey(name)) {
                host.tell(player, cfg.message("rtp.portal.exists",
                        "{prefix} &cA portal named &f{portal} &calready exists. Remove it first.", "{portal}", name));
                return false;
            }
            NativeRtp.Portal portal = new NativeRtp.Portal(name, pair[0].world, pair[0].x, pair[0].y, pair[0].z,
                    pair[1].x, pair[1].y, pair[1].z, location);
            Map<String, NativeRtp.Portal> next = new LinkedHashMap<String, NativeRtp.Portal>(fresh.portals);
            next.put(name, portal);
            save(host, file, lines, "portals", portalsSection(next));
            selections.remove(id);
            host.tell(player, cfg.message("rtp.portal.created",
                    "{prefix} &aCreated the portal &f{portal} &a({size} blocks), sending players to &f{location}&a.",
                    "{portal}", name, "{size}", Long.toString(portal.volume()), "{location}", fresh.destination(portal)));
            return true;
        } catch (IllegalArgumentException invalid) {
            host.tell(player, invalid(cfg, invalid.getMessage()));
        } catch (IOException failed) {
            host.tell(player, saveFailed(cfg, failed));
        }
        return false;
    }

    /** {@code /rtp portal remove <name>}. */
    public <P> boolean removePortal(Host<P> host, Reply actor, String rawName) {
        NativeConfig cfg = host.config();
        String name = rawName.toLowerCase(Locale.ROOT);
        Path file = ConfigLayout.featureFile(host.dataDirectory(), NativeRtp.FILE);
        try {
            List<String> lines = lines(file);
            NativeRtp.Settings fresh = NativeRtp.Settings.read(NativeYaml.parse(lines), cfg.raw());
            if (!fresh.portals.containsKey(name)) {
                actor.send(cfg.message("rtp.portal.unknown", "{prefix} &cNo portal named &f{portal}&c.", "{portal}", name));
                return false;
            }
            Map<String, NativeRtp.Portal> next = new LinkedHashMap<String, NativeRtp.Portal>(fresh.portals);
            next.remove(name);
            save(host, file, lines, "portals", portalsSection(next));
            actor.send(cfg.message("rtp.portal.removed", "{prefix} &eRemoved the portal &f{portal}&e.", "{portal}", name));
            return true;
        } catch (IllegalArgumentException invalid) {
            actor.send(invalid(cfg, invalid.getMessage()));
        } catch (IOException failed) {
            actor.send(saveFailed(cfg, failed));
        }
        return false;
    }

    /** {@code /rtp portal list}. */
    public void listPortals(Host<?> host, Reply actor) {
        NativeConfig cfg = host.config();
        NativeRtp.Settings current = settings(host);
        if (current.portals.isEmpty()) {
            actor.send(cfg.message("rtp.portal.none",
                    "{prefix} &7There are no random teleport portals yet. Make one with &f/rtp portal pos1&7."));
            return;
        }
        actor.send(cfg.message("rtp.portal.list", "{prefix} &dRandom teleport portals (&f{count}&d):",
                "{count}", Integer.toString(current.portals.size())));
        for (NativeRtp.Portal portal : new TreeMap<String, NativeRtp.Portal>(current.portals).values()) {
            actor.send(cfg.message("rtp.portal.list-entry",
                    " &8- &f{portal}&7: &f{world} {from} &7to &f{to}&7, to &f{location}",
                    "{portal}", portal.name, "{world}", NativeRtp.label(portal.world),
                    "{from}", portal.minX + ", " + portal.minY + ", " + portal.minZ,
                    "{to}", portal.maxX + ", " + portal.maxY + ", " + portal.maxZ,
                    "{location}", current.destination(portal)));
        }
    }

    /** Portal names, for completion. */
    public List<String> portalNames(Host<?> host) {
        return new ArrayList<String>(new TreeSet<String>(settings(host).portals.keySet()));
    }

    /** Location names and enabled worlds, for completion and {@code /rtp list}. */
    public List<String> destinations(Host<?> host) {
        NativeRtp.Settings current = settings(host);
        TreeSet<String> names = new TreeSet<String>(current.locations.keySet());
        for (String id : host.worldIds()) {
            if (!current.disabled(id)) names.add(NativeRtp.label(id));
        }
        return new ArrayList<String>(names);
    }

    // -- /rtp info, /rtp list -------------------------------------------------------------------

    public void list(Host<?> host, Reply actor) {
        actor.send(host.config().message("rtp.locations", "{prefix} &dRandom teleport locations: &f{locations}",
                "{locations}", join(destinations(host))));
    }

    public void info(Host<?> host, Reply actor, String requested, String currentWorld) {
        NativeConfig cfg = host.config();
        NativeRtp.Settings current = settings(host);
        NativeRtp.Resolved where = current.resolve(requested, currentWorld, host.worldIds());
        if (where == null) {
            actor.send(cfg.message("rtp.unknown-location",
                    "{prefix} &cNo random teleport location or world named &f{location}&c.",
                    "{location}", requested == null ? current.defaultLocation : requested));
            return;
        }
        NativeRtp.Area area = where.area;
        NativeRtp.World world = host.world(where.worldId);
        String center = area.centerX != null && area.centerZ != null
                ? (long) Math.floor(area.centerX) + ", " + (long) Math.floor(area.centerZ)
                : world == null ? "world border"
                : (long) Math.floor(world.borderCenterX()) + ", " + (long) Math.floor(world.borderCenterZ()) + " (world border)";
        String max = String.valueOf(NativeRtp.plain(area.maxRange != null ? area.maxRange : current.defaultMaxRange));
        String height = (area.minY == null ? "auto" : area.minY.toString()) + " to " + (area.maxY == null ? "auto" : area.maxY.toString());
        actor.send(cfg.message("rtp.info",
                "{prefix} &d{location}&7: world &f{world}&7, centre &f{center}&7, range &f{min}&7-&f{max}&7, shape &f{shape}&7, height &f{height}",
                "{location}", where.name, "{world}", NativeRtp.label(where.worldId), "{center}", center,
                "{min}", String.valueOf(NativeRtp.plain(area.minRange)), "{max}", max,
                "{shape}", area.shape.name().toLowerCase(Locale.ROOT), "{height}", height));
    }

    // -- /settpr --------------------------------------------------------------------------------

    /**
     * {@code /settpr <location> <center|minrange|maxrange|shape|miny|maxy|world|remove> [value]}.
     * {@code here} is where the player stands, or null for the console.
     */
    public boolean set(Host<?> host, Reply actor, Homes.Position here, String rawName, String rawKey, String value) {
        NativeConfig cfg = host.config();
        String name = rawName.toLowerCase(Locale.ROOT);
        String key = rawKey.toLowerCase(Locale.ROOT);
        if (!NativeRtp.validName(name) || !NativeRtp.SET_KEYS.contains(key)) {
            actor.send(invalid(cfg, "use /settpr <location> <center|minrange|maxrange|shape|miny|maxy|world|remove> [value]"));
            return false;
        }
        boolean needsValue = !key.equals("center") && !key.equals("remove");
        if (needsValue != (value != null)) {
            actor.send(invalid(cfg, "use /settpr <location> " + key + (needsValue ? " <value>" : "")));
            return false;
        }
        if (key.equals("center") && here == null) {
            actor.send(cfg.message("error.player-only", "{prefix} &cThis command can only be used by players."));
            return false;
        }
        Path file = ConfigLayout.featureFile(host.dataDirectory(), NativeRtp.FILE);
        try {
            List<String> lines = lines(file);
            NativeYaml yaml = NativeYaml.parse(lines);
            NativeRtp.Settings.read(yaml, cfg.raw());
            NativeYaml.Section section = yaml.root().section("locations");
            Map<String, Object> locations = section == null ? new LinkedHashMap<String, Object>() : section.toMap();
            Map<String, Object> next = NativeRtp.applySet(locations, name, key, value, here, host.worldIds());
            save(host, file, lines, "locations", next);
            if (key.equals("remove")) {
                actor.send(cfg.message("rtp.removed", "{prefix} &eRemoved the random teleport location &f{location}&e.",
                        "{location}", name));
            } else {
                String shown = value;
                if (key.equals("center")) shown = (long) Math.floor(here.x) + ", " + (long) Math.floor(here.z);
                actor.send(cfg.message("rtp.set", "{prefix} &aSet &f{key} &aof &f{location} &ato &f{value}&a.",
                        "{location}", name, "{key}", key, "{value}", shown));
            }
            return true;
        } catch (NativeRtp.UnknownLocation unknown) {
            actor.send(cfg.message("rtp.unknown-location",
                    "{prefix} &cNo random teleport location or world named &f{location}&c.", "{location}", name));
        } catch (IllegalArgumentException invalid) {
            actor.send(invalid(cfg, invalid.getMessage()));
        } catch (IOException failed) {
            actor.send(saveFailed(cfg, failed));
        }
        return false;
    }

    // -- Helpers --------------------------------------------------------------------------------

    /** Writes {@code section} as {@code key} of rtp.yml after checking the whole result reads, then reloads. */
    private void save(Host<?> host, Path file, List<String> lines, String key, Map<String, Object> section) throws IOException {
        List<String> next = NativeYaml.replaceTopLevel(lines, key, section);
        NativeRtp.Settings.read(NativeYaml.parse(next), host.config().raw());
        NativeYaml.writeAtomically(file, next);
        reload(host.dataDirectory(), host.config().raw());
    }

    private static Map<String, Object> portalsSection(Map<String, NativeRtp.Portal> portals) {
        Map<String, Object> section = new LinkedHashMap<String, Object>();
        for (NativeRtp.Portal portal : new TreeMap<String, NativeRtp.Portal>(portals).values()) {
            section.put(portal.name, portal.toYaml());
        }
        return section;
    }

    private static List<String> lines(Path file) throws IOException {
        return Files.isRegularFile(file) ? Files.readAllLines(file, StandardCharsets.UTF_8) : Collections.<String>emptyList();
    }

    private static NativeConfig.Message invalid(NativeConfig cfg, String reason) {
        return cfg.message("rtp.invalid-value", "{prefix} &c{reason}", "{reason}", String.valueOf(reason));
    }

    private static NativeConfig.Message saveFailed(NativeConfig cfg, IOException failed) {
        return cfg.message("rtp.save-failed", "{prefix} &cCould not save rtp.yml: {reason}",
                "{reason}", String.valueOf(failed.getMessage()));
    }

    private static String seconds(long millis) {
        return ((millis + 999) / 1000) + "s";
    }

    private static String coordinate(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static String join(List<String> values) {
        StringBuilder out = new StringBuilder();
        for (String value : values) {
            if (out.length() > 0) out.append(", ");
            out.append(value);
        }
        return out.toString();
    }
}
