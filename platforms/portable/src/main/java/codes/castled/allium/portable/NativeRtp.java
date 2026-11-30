package codes.castled.allium.portable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Random teleport for native Fabric and NeoForge servers: {@code rtp.yml} (the same file and keys as
 * on Bukkit), the search for a safe spot over a loader's {@link World}, portals, and the edits that
 * {@code /rtp portal} and {@code /settpr} make to the file.
 *
 * <p>World names in {@code rtp.yml} may be dimension ids ({@code minecraft:the_nether}), their path
 * ({@code the_nether}), or Bukkit's default world names ({@code world}, {@code world_nether},
 * {@code world_the_end}), so one file works on every platform.
 */
public final class NativeRtp {
    public static final String FILE = "rtp.yml";
    /** Blocks kept clear of the world border, so the player's footprint and neighbours fit inside. */
    static final double BORDER_MARGIN = 8;
    static final int NETHER_MIN_Y = 32;
    static final int NETHER_MAX_Y = 120;
    static final int MAX_COORDINATE = 30000000;
    static final int MIN_PORTAL_Y = -2048;
    static final int MAX_PORTAL_Y = 4096;
    /** Blocks never landed in or on, whatever {@code avoid-blocks} says. */
    static final List<String> HAZARDS = Arrays.asList("LAVA", "FIRE", "SOUL_FIRE", "MAGMA_BLOCK", "CACTUS",
            "COBWEB", "POWDER_SNOW", "SWEET_BERRY_BUSH", "WITHER_ROSE", "CAMPFIRE", "SOUL_CAMPFIRE",
            "NETHER_PORTAL", "END_PORTAL", "END_GATEWAY", "POINTED_DRIPSTONE");
    static final List<String> SET_KEYS = Arrays.asList("center", "minrange", "maxrange", "shape", "miny", "maxy",
            "world", "remove");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    private NativeRtp() {}

    public enum Shape { SQUARE, CIRCLE }

    /**
     * A loaded world, read on the server thread. Coordinates are block coordinates; {@link #loadChunk}
     * runs before any block of that chunk is read.
     */
    public interface World {
        /** The dimension id, e.g. {@code minecraft:overworld}. */
        String id();

        /** Whether the world has a roof (the nether), so spots are searched upward below it. */
        boolean hasCeiling();

        /** The lowest block height. */
        int minY();

        /** The highest block height (inclusive). */
        int maxY();

        double borderCenterX();

        double borderCenterZ();

        double borderSize();

        /** Loads (and generates, if needed) the chunk, so its blocks can be read. */
        void loadChunk(int chunkX, int chunkZ);

        /** The height of the highest motion-blocking block of the column, ignoring leaves; below {@link #minY()} for none. */
        int surfaceY(int x, int z);

        /** The height of the column's highest motion-blocking block, leaves included ({@code /top}). */
        default int topY(int x, int z) {
            return surfaceY(x, z);
        }

        /** The block's id, e.g. {@code minecraft:stone}. */
        String blockId(int x, int y, int z);

        /** Whether the block's top face is full and solid, so a player can stand on it. */
        boolean sturdyTop(int x, int y, int z);

        /** Whether a player's body can be in the block: nothing to collide with and no fluid. */
        boolean open(int x, int y, int z);

        /** The biome id at the block, e.g. {@code minecraft:plains}, or null when unknown. */
        String biome(int x, int y, int z);
    }

    /**
     * Where to search. A null centre is the world border's centre, a null maximum range is
     * {@code default-max-range}, and null heights are the world's own (32 to 120 under a roof).
     */
    public static final class Area {
        public final String world;
        public final Double centerX;
        public final Double centerZ;
        public final double minRange;
        public final Double maxRange;
        public final Shape shape;
        public final Integer minY;
        public final Integer maxY;
        public final BigDecimal cost;

        public Area(String world, Double centerX, Double centerZ, double minRange, Double maxRange, Shape shape,
                    Integer minY, Integer maxY, BigDecimal cost) {
            if (world == null || world.trim().isEmpty()) throw new IllegalArgumentException("a location needs a world");
            if (Double.isNaN(minRange) || Double.isInfinite(minRange) || minRange < 0) {
                throw new IllegalArgumentException("min-range must be 0 or more");
            }
            if (maxRange != null && (maxRange.isNaN() || maxRange.isInfinite() || maxRange <= minRange)) {
                throw new IllegalArgumentException("max-range must be larger than min-range");
            }
            if (minY != null && maxY != null && maxY <= minY) throw new IllegalArgumentException("max-y must be above min-y");
            if (centerX != null && (centerX.isNaN() || centerX.isInfinite())
                    || centerZ != null && (centerZ.isNaN() || centerZ.isInfinite())) {
                throw new IllegalArgumentException("center must be finite");
            }
            if (cost != null && cost.signum() < 0) throw new IllegalArgumentException("cost cannot be negative");
            this.world = world.trim();
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.minRange = minRange;
            this.maxRange = maxRange;
            this.shape = shape == null ? Shape.SQUARE : shape;
            this.minY = minY;
            this.maxY = maxY;
            this.cost = cost;
        }

        static Area of(String world) {
            return new Area(world, null, null, 0, null, Shape.SQUARE, null, null, null);
        }
    }

    /**
     * A portal: the blocks from {@code (minX, minY, minZ)} to {@code (maxX, maxY, maxZ)} of
     * {@code world}, both corners included. Walking into it sends a player to a random spot of
     * {@code location}, or of {@code default-location} in the portal's world when that is null.
     */
    public static final class Portal {
        public final String name;
        public final String world;
        public final int minX, minY, minZ, maxX, maxY, maxZ;
        public final String location;

        public Portal(String name, String world, int x1, int y1, int z1, int x2, int y2, int z2, String location) {
            if (!validName(name)) throw new IllegalArgumentException("invalid portal name '" + name + "'");
            if (world == null || world.trim().isEmpty()) throw new IllegalArgumentException("portal " + name + " needs a world");
            if (location != null && !validName(location)) {
                throw new IllegalArgumentException("portals." + name + ".location must be a location or world name");
            }
            for (int value : new int[]{x1, z1, x2, z2}) {
                if (Math.abs(value) > MAX_COORDINATE) throw new IllegalArgumentException("portal " + name + " is outside the world");
            }
            for (int value : new int[]{y1, y2}) {
                if (value < MIN_PORTAL_Y || value > MAX_PORTAL_Y) {
                    throw new IllegalArgumentException("portal " + name + " is outside the world's height");
                }
            }
            this.name = name.toLowerCase(Locale.ROOT);
            this.world = world.trim();
            this.minX = Math.min(x1, x2);
            this.minY = Math.min(y1, y2);
            this.minZ = Math.min(z1, z2);
            this.maxX = Math.max(x1, x2);
            this.maxY = Math.max(y1, y2);
            this.maxZ = Math.max(z1, z2);
            this.location = location;
        }

        /** Whether the block at {@code (x, y, z)} of {@code worldId} is part of the portal. */
        public boolean contains(String worldId, int x, int y, int z) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ
                    && sameWorld(world, worldId);
        }

        /** How many blocks the portal spans. */
        public long volume() {
            return (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        }

        Map<String, Object> toYaml() {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("world", world);
            out.put("from", corner(minX, minY, minZ));
            out.put("to", corner(maxX, maxY, maxZ));
            if (location != null) out.put("location", location);
            return out;
        }

        private static Map<String, Object> corner(int x, int y, int z) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("x", x);
            out.put("y", y);
            out.put("z", z);
            return out;
        }
    }

    /** A resolved destination: its name, its area and the id of its loaded world. */
    public static final class Resolved {
        public final String name;
        public final Area area;
        public final String worldId;

        Resolved(String name, Area area, String worldId) {
            this.name = name;
            this.area = area;
            this.worldId = worldId;
        }
    }

    /** {@code rtp.yml} as native servers use it, plus {@code teleport.cooldowns.rtp} from config.yml. */
    public static final class Settings {
        public final String defaultLocation;
        public final boolean perLocationPermission;
        public final int findAttempts;
        public final double defaultMaxRange;
        public final BigDecimal cost;
        public final Set<String> excludedBiomes;
        public final List<String> avoidBlocks;
        public final Set<String> disabledWorlds;
        public final String disabledWorldRedirect;
        public final Map<String, Area> locations;
        public final Map<String, Portal> portals;
        public final long portalCooldownSeconds;
        public final long cooldownSeconds;

        Settings(String defaultLocation, boolean perLocationPermission, int findAttempts, double defaultMaxRange,
                 BigDecimal cost, Set<String> excludedBiomes, List<String> avoidBlocks, Set<String> disabledWorlds,
                 String disabledWorldRedirect, Map<String, Area> locations, Map<String, Portal> portals,
                 long portalCooldownSeconds, long cooldownSeconds) {
            if (findAttempts < 1 || findAttempts > 200) throw new IllegalArgumentException("find-attempts must be 1 to 200");
            if (Double.isNaN(defaultMaxRange) || Double.isInfinite(defaultMaxRange) || defaultMaxRange < 16) {
                throw new IllegalArgumentException("default-max-range must be at least 16");
            }
            if (portalCooldownSeconds < 0 || portalCooldownSeconds > 86400) {
                throw new IllegalArgumentException("portal-cooldown must be 0 to 86400 seconds");
            }
            if (cooldownSeconds < 0) throw new IllegalArgumentException("teleport.cooldowns.rtp cannot be negative");
            this.defaultLocation = defaultLocation == null || defaultLocation.trim().isEmpty() ? "{world}" : defaultLocation.trim();
            this.perLocationPermission = perLocationPermission;
            this.findAttempts = findAttempts;
            this.defaultMaxRange = defaultMaxRange;
            this.cost = cost;
            this.excludedBiomes = Collections.unmodifiableSet(excludedBiomes);
            this.avoidBlocks = Collections.unmodifiableList(avoidBlocks);
            this.disabledWorlds = Collections.unmodifiableSet(disabledWorlds);
            this.disabledWorldRedirect = disabledWorldRedirect;
            this.locations = Collections.unmodifiableMap(locations);
            this.portals = Collections.unmodifiableMap(portals);
            this.portalCooldownSeconds = portalCooldownSeconds;
            this.cooldownSeconds = cooldownSeconds;
        }

        /** Reads {@code rtp} (rtp.yml) and the {@code /rtp} cooldown of {@code config} (config.yml). */
        public static Settings read(NativeYaml rtp, NativeYaml config) {
            NativeYaml.Section root = rtp.root();
            Map<String, Area> locations = new LinkedHashMap<String, Area>();
            NativeYaml.Section named = root.section("locations");
            if (named != null) {
                for (String name : named.keys()) {
                    if (!validName(name)) throw new IllegalArgumentException("invalid location name '" + name + "'");
                    NativeYaml.Section area = named.section(name);
                    if (area == null) throw new IllegalArgumentException("locations." + name + " must be a section");
                    if (locations.put(name.toLowerCase(Locale.ROOT), readArea(name, area)) != null) {
                        throw new IllegalArgumentException("two locations are named " + name.toLowerCase(Locale.ROOT));
                    }
                }
            }
            Set<String> biomes = new LinkedHashSet<String>();
            for (String biome : root.getStringList("excluded-biomes")) biomes.add(biomeKey(biome));
            List<String> avoid = new ArrayList<String>();
            for (String block : root.getStringList("avoid-blocks")) avoid.add(block.trim().toUpperCase(Locale.ROOT));
            Set<String> disabled = new LinkedHashSet<String>();
            for (String world : root.getStringList("disabled-worlds")) disabled.add(world.trim().toLowerCase(Locale.ROOT));
            String redirect = root.getString("disabled-world-redirect", "").trim();
            return new Settings(
                    root.getString("default-location", "{world}"),
                    bool(root, "per-location-permission", false),
                    (int) whole(root, "find-attempts", 24),
                    decimal(root, "default-max-range", 5000),
                    money(root.getString("cost", "0"), "cost"),
                    biomes, avoid, disabled,
                    redirect.isEmpty() ? null : redirect,
                    locations,
                    readPortals(root),
                    whole(root, "portal-cooldown", 5),
                    config == null ? 300 : config.getLong("teleport.cooldowns.rtp", 300));
        }

        static Settings defaults() {
            return read(NativeYaml.empty(), null);
        }

        /**
         * The destination {@code requested} names (default-location when null, {@code {world}} replaced by
         * {@code currentWorld}): a named location, else a loaded world. Null when neither exists.
         */
        public Resolved resolve(String requested, String currentWorld, Collection<String> worldIds) {
            String name = (requested == null ? defaultLocation : requested).replace("{world}", currentWorld).trim();
            Area named = locations.get(name.toLowerCase(Locale.ROOT));
            if (named != null) {
                String id = matchWorld(named.world, worldIds);
                return id == null ? null : new Resolved(name.toLowerCase(Locale.ROOT), named, id);
            }
            String id = matchWorld(name, worldIds);
            return id == null ? null : new Resolved(name, Area.of(id), id);
        }

        public boolean disabled(String worldId) {
            for (String name : disabledWorlds) {
                if (sameWorld(name, worldId)) return true;
            }
            return false;
        }

        /** The portal holding the block at {@code (x, y, z)} of {@code worldId}, or null. */
        public Portal portalAt(String worldId, int x, int y, int z) {
            for (Portal portal : portals.values()) {
                if (portal.contains(worldId, x, y, z)) return portal;
            }
            return null;
        }

        /** The price of a random teleport to {@code area}: its own cost, else the global one. */
        public BigDecimal costOf(Area area) {
            return area.cost != null ? area.cost : cost;
        }

        /** Where {@code portal} sends players: its location, else default-location in its world. */
        public String destination(Portal portal) {
            return portal.location != null ? portal.location : defaultLocation.replace("{world}", portal.world);
        }
    }

    // -- Reading -------------------------------------------------------------------------------

    private static Area readArea(String name, NativeYaml.Section area) {
        NativeYaml.Section center = area.section("center");
        String shape = area.getString("shape", "square").trim().toLowerCase(Locale.ROOT);
        if (!shape.equals("square") && !shape.equals("circle")) {
            throw new IllegalArgumentException("locations." + name + ".shape must be square or circle");
        }
        String cost = area.getString("cost", null);
        try {
            return new Area(area.getString("world", name),
                    center == null ? null : optionalDecimal(center, "x"),
                    center == null ? null : optionalDecimal(center, "z"),
                    decimal(area, "min-range", 0),
                    optionalDecimal(area, "max-range"),
                    shape.equals("circle") ? Shape.CIRCLE : Shape.SQUARE,
                    optionalWhole(area, "min-y"),
                    optionalWhole(area, "max-y"),
                    cost == null ? null : money(cost, "locations." + name + ".cost"));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("locations." + name + ": " + invalid.getMessage());
        }
    }

    private static Map<String, Portal> readPortals(NativeYaml.Section root) {
        Map<String, Portal> portals = new LinkedHashMap<String, Portal>();
        NativeYaml.Section section = root.section("portals");
        if (section == null) return portals;
        for (String name : section.keys()) {
            NativeYaml.Section portal = section.section(name);
            if (portal == null) throw new IllegalArgumentException("portals." + name + " must be a section");
            int[] values = new int[6];
            int i = 0;
            for (String corner : new String[]{"from", "to"}) {
                NativeYaml.Section point = portal.section(corner);
                for (String axis : new String[]{"x", "y", "z"}) {
                    Integer value;
                    try {
                        value = point == null ? null : optionalWhole(point, axis);
                    } catch (IllegalArgumentException invalid) {
                        value = null;
                    }
                    if (value == null) {
                        throw new IllegalArgumentException("portals." + name + "." + corner + "." + axis + " must be a whole number");
                    }
                    values[i++] = value;
                }
            }
            String location = portal.getString("location", "").trim();
            Portal read = new Portal(name, portal.getString("world", ""), values[0], values[1], values[2],
                    values[3], values[4], values[5], location.isEmpty() ? null : location);
            if (portals.put(read.name, read) != null) throw new IllegalArgumentException("two portals are named " + read.name);
        }
        return portals;
    }

    private static boolean bool(NativeYaml.Section section, String key, boolean fallback) {
        String raw = section.getString(key, null);
        if (raw == null) return fallback;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.equals("true") || lower.equals("yes") || lower.equals("on")) return true;
        if (lower.equals("false") || lower.equals("no") || lower.equals("off")) return false;
        throw new IllegalArgumentException(key + " must be true or false");
    }

    private static long whole(NativeYaml.Section section, String key, long fallback) {
        Integer value = optionalWhole(section, key);
        return value == null ? fallback : value;
    }

    private static Integer optionalWhole(NativeYaml.Section section, String key) {
        String raw = section.getString(key, null);
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            return Integer.valueOf(raw.trim());
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException(key + " must be a whole number");
        }
    }

    private static double decimal(NativeYaml.Section section, String key, double fallback) {
        Double value = optionalDecimal(section, key);
        return value == null ? fallback : value;
    }

    private static Double optionalDecimal(NativeYaml.Section section, String key) {
        String raw = section.getString(key, null);
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            double value = Double.parseDouble(raw.trim());
            if (Double.isNaN(value) || Double.isInfinite(value)) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException(key + " must be a number");
        }
    }

    /** {@code 12.50} or {@code 12}: never negative, at most two decimals. */
    static BigDecimal money(String text, String what) {
        try {
            BigDecimal value = new BigDecimal(text == null ? "0" : text.trim());
            if (value.signum() < 0 || value.scale() > 2 || value.compareTo(new BigDecimal("1000000000000")) > 0) {
                throw new NumberFormatException();
            }
            return value.setScale(2, java.math.RoundingMode.UNNECESSARY);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException(what + " must be an amount like 25 or 12.50");
        }
    }

    public static boolean validName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    /** {@code minecraft:deep_ocean} and {@code DEEP_OCEAN} both become {@code deep_ocean}. */
    public static String biomeKey(String biome) {
        String key = biome.trim().toLowerCase(Locale.ROOT);
        return key.startsWith("minecraft:") ? key.substring("minecraft:".length()) : key;
    }

    // -- World names ---------------------------------------------------------------------------

    /**
     * The loaded world {@code requested} names: an id ({@code minecraft:the_nether}), its path
     * ({@code the_nether}) or a Bukkit default name ({@code world}, {@code world_nether},
     * {@code world_the_end}, {@code nether}, {@code end}). Null when none matches.
     */
    public static String matchWorld(String requested, Collection<String> worldIds) {
        if (requested == null) return null;
        String wanted = requested.trim().toLowerCase(Locale.ROOT);
        if (wanted.isEmpty()) return null;
        for (String id : worldIds) {
            if (id.equalsIgnoreCase(wanted)) return id;
        }
        String alias = bukkitAlias(wanted);
        for (String id : worldIds) {
            String lower = id.toLowerCase(Locale.ROOT);
            if (lower.equals("minecraft:" + wanted) || alias != null && lower.equals(alias)) return id;
        }
        for (String id : worldIds) {
            String lower = id.toLowerCase(Locale.ROOT);
            int colon = lower.indexOf(':');
            if (colon >= 0 && lower.substring(colon + 1).equals(wanted)) return id;
        }
        return null;
    }

    /** Whether {@code configured} (any name {@link #matchWorld} accepts) names the world {@code worldId}. */
    public static boolean sameWorld(String configured, String worldId) {
        return worldId != null && matchWorld(configured, Collections.singletonList(worldId)) != null;
    }

    /** How a world is shown to players: the path of a vanilla id ({@code the_nether}), else the whole id. */
    public static String label(String worldId) {
        return worldId != null && worldId.startsWith("minecraft:") ? worldId.substring("minecraft:".length()) : worldId;
    }

    private static String bukkitAlias(String name) {
        if (name.equals("world") || name.equals("overworld")) return "minecraft:overworld";
        if (name.equals("world_nether") || name.equals("nether")) return "minecraft:the_nether";
        if (name.equals("world_the_end") || name.equals("end")) return "minecraft:the_end";
        return null;
    }

    // -- Searching ------------------------------------------------------------------------------

    /**
     * One try: a random column of the area's ring inside the world border, its chunk loaded, and the
     * spot to stand on there, or null when that column has none.
     */
    public static Homes.Position attempt(World world, Area area, Settings settings, Random random) {
        double centerX = area.centerX != null ? area.centerX : world.borderCenterX();
        double centerZ = area.centerZ != null ? area.centerZ : world.borderCenterZ();
        double max = area.maxRange != null ? area.maxRange : settings.defaultMaxRange;
        if (max <= area.minRange) return null;
        double[] offset = offset(area.shape, area.minRange, max, random);
        int x = (int) Math.floor(centerX + offset[0]);
        int z = (int) Math.floor(centerZ + offset[1]);
        if (Math.abs(x) >= MAX_COORDINATE - 16 || Math.abs(z) >= MAX_COORDINATE - 16) return null;
        if (!insideBorder(world, x + 0.5, z + 0.5)) return null;
        world.loadChunk(x >> 4, z >> 4);
        return evaluate(world, x, z, area, settings, random.nextFloat() * 360F - 180F);
    }

    /** The spot to stand on in the loaded column {@code (x, z)}, or null. */
    static Homes.Position evaluate(World world, int x, int z, Area area, Settings settings, float yaw) {
        boolean ceiling = world.hasCeiling();
        int lowest = world.minY() + 1;
        int highest = world.maxY() - 1;
        int minY = Math.max(lowest, area.minY != null ? area.minY : ceiling ? NETHER_MIN_Y : lowest);
        int maxY = Math.min(highest, area.maxY != null ? area.maxY : ceiling ? NETHER_MAX_Y : highest);
        if (maxY < minY) return null;
        int y;
        if (ceiling || area.maxY != null && area.maxY < highest) {
            y = Integer.MIN_VALUE;
            for (int at = minY; at <= maxY; at++) {
                if (standable(world, x, at, z, settings)) {
                    y = at;
                    break;
                }
            }
        } else {
            int top = world.surfaceY(x, z);
            if (top < world.minY()) return null;
            y = top + 1;
            if (!standable(world, x, y, z, settings)) return null;
        }
        if (y == Integer.MIN_VALUE || y < minY || y > maxY) return null;
        String biome = world.biome(x, y, z);
        if (biome != null && settings.excludedBiomes.contains(biomeKey(biome))) return null;
        return new Homes.Position(world.id(), x + 0.5, y, z + 0.5, yaw, 0F);
    }

    /**
     * Whether a player can stand at {@code (x, y, z)}: solid ground below, room for a body and nothing
     * harmful, whatever rtp.yml avoids ({@code /top}, {@code /bottom}).
     */
    public static boolean safeSpot(World world, int x, int y, int z) {
        return standable(world, x, y, z, Defaults.SETTINGS);
    }

    /**
     * The safe spot nearest the column {@code (x, z)}, searched in growing square rings out to
     * {@code radius} columns, or null when there is none ({@code /world}). Columns outside the border
     * are skipped, and each chunk is loaded before it is read.
     */
    public static Homes.Position safeSpotNear(World world, int x, int z, int radius, float yaw) {
        Area area = Area.of(world.id());
        for (int ring = 0; ring <= radius; ring++) {
            for (int dx = -ring; dx <= ring; dx++) {
                for (int dz = -ring; dz <= ring; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    int cx = x + dx;
                    int cz = z + dz;
                    if (!insideBorder(world, cx + 0.5, cz + 0.5)) continue;
                    world.loadChunk(cx >> 4, cz >> 4);
                    Homes.Position spot = evaluate(world, cx, cz, area, Defaults.SETTINGS, yaw);
                    if (spot != null) return spot;
                }
            }
        }
        return null;
    }

    private static final class Defaults {
        static final Settings SETTINGS = Settings.defaults();
    }

    /** Solid ground below {@code y}, room for a body at {@code y} and {@code y + 1}, and nothing to avoid. */
    static boolean standable(World world, int x, int y, int z, Settings settings) {
        if (!world.sturdyTop(x, y - 1, z) || avoided(world.blockId(x, y - 1, z), settings)) return false;
        for (int dy = 0; dy <= 1; dy++) {
            if (!world.open(x, y + dy, z) || avoided(world.blockId(x, y + dy, z), settings)) return false;
        }
        return true;
    }

    static boolean avoided(String blockId, Settings settings) {
        if (blockId == null) return false;
        String full = blockId.toUpperCase(Locale.ROOT);
        int colon = full.indexOf(':');
        String name = colon < 0 ? full : full.substring(colon + 1);
        return matches(HAZARDS, name) || matches(settings.avoidBlocks, name) || matches(settings.avoidBlocks, full);
    }

    static boolean insideBorder(World world, double x, double z) {
        double half = world.borderSize() / 2 - BORDER_MARGIN;
        return half > 0 && Math.abs(x - world.borderCenterX()) <= half && Math.abs(z - world.borderCenterZ()) <= half;
    }

    /**
     * A random {x, z} offset from the centre, evenly spread over the ring between {@code min} and
     * {@code max}. Square: a rectangle {@code [min, max] x [-min, max]} rotated a random quarter turn,
     * which tiles the square ring exactly. Circle: a uniform angle and a radius weighted by area.
     */
    static double[] offset(Shape shape, double min, double max, Random random) {
        if (shape == Shape.CIRCLE) {
            double angle = random.nextDouble() * 2 * Math.PI;
            double radius = Math.sqrt(random.nextDouble() * (max * max - min * min) + min * min);
            return new double[]{Math.cos(angle) * radius, Math.sin(angle) * radius};
        }
        double rectX = random.nextDouble() * (max - min) + min;
        double rectZ = random.nextDouble() * (max + min) - min;
        switch (random.nextInt(4)) {
            case 0: return new double[]{rectX, rectZ};
            case 1: return new double[]{-rectZ, rectX};
            case 2: return new double[]{-rectX, -rectZ};
            default: return new double[]{rectZ, -rectX};
        }
    }

    /** Whether {@code name} matches an exact pattern or one with a single {@code *} ({@code *_LEAVES}). */
    static boolean matches(List<String> patterns, String name) {
        for (String pattern : patterns) {
            int star = pattern.indexOf('*');
            if (star < 0 ? name.equals(pattern)
                    : name.length() >= pattern.length() - 1
                    && name.startsWith(pattern.substring(0, star)) && name.endsWith(pattern.substring(star + 1))) {
                return true;
            }
        }
        return false;
    }

    // -- Editing rtp.yml -----------------------------------------------------------------------

    /**
     * {@code locations} (the raw section of rtp.yml) with {@code /settpr <name> <key> [value]} applied.
     * {@code here} is where the player stands (for {@code center} and a new location's world), or null.
     * Throws {@link IllegalArgumentException} with the reason for a bad value.
     */
    static Map<String, Object> applySet(Map<String, Object> locations, String name, String key, String value,
                                        Homes.Position here, Collection<String> worldIds) {
        Map<String, Object> out = new LinkedHashMap<String, Object>(locations);
        String existingKey = null;
        for (String candidate : out.keySet()) {
            if (candidate.equalsIgnoreCase(name)) existingKey = candidate;
        }
        if (key.equals("remove")) {
            if (existingKey == null) throw new UnknownLocation(name);
            out.remove(existingKey);
            return out;
        }
        Object current = existingKey == null ? null : out.get(existingKey);
        @SuppressWarnings("unchecked")
        Map<String, Object> area = current instanceof Map
                ? new LinkedHashMap<String, Object>((Map<String, Object>) current) : new LinkedHashMap<String, Object>();
        if (!area.containsKey("world") && !key.equals("world")) {
            area.put("world", here != null ? here.world : name);
        }
        switch (key) {
            case "center":
                if (here == null) throw new IllegalArgumentException("only players can set a centre");
                Map<String, Object> center = new LinkedHashMap<String, Object>();
                center.put("x", Math.floor(here.x) + 0.5);
                center.put("z", Math.floor(here.z) + 0.5);
                area.put("world", here.world);
                area.put("center", center);
                break;
            case "minrange":
            case "maxrange":
                double range = parseNumber(value, key);
                if (range < 0) throw new IllegalArgumentException(key + " cannot be negative");
                area.put(key.equals("minrange") ? "min-range" : "max-range", plain(range));
                break;
            case "shape":
                String shape = value.toLowerCase(Locale.ROOT);
                if (!shape.equals("square") && !shape.equals("circle")) throw new IllegalArgumentException("shape must be square or circle");
                area.put("shape", shape);
                break;
            case "miny":
            case "maxy":
                String path = key.equals("miny") ? "min-y" : "max-y";
                if (value.equalsIgnoreCase("none") || value.equalsIgnoreCase("auto")) {
                    area.remove(path);
                } else {
                    try {
                        area.put(path, Integer.parseInt(value));
                    } catch (NumberFormatException invalid) {
                        throw new IllegalArgumentException(key + " must be a whole number or none");
                    }
                }
                break;
            case "world":
                if (matchWorld(value, worldIds) == null) throw new IllegalArgumentException("no world named " + value);
                area.put("world", value);
                break;
            default:
                throw new IllegalArgumentException("unknown setting " + key);
        }
        out.put(existingKey != null ? existingKey : name, area);
        return out;
    }

    /** {@code /settpr} named a location that does not exist. */
    static final class UnknownLocation extends IllegalArgumentException {
        UnknownLocation(String name) {
            super(name);
        }
    }

    private static double parseNumber(String value, String key) {
        try {
            double parsed = Double.parseDouble(value);
            if (Double.isNaN(parsed) || Double.isInfinite(parsed)) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException(key + " must be a number");
        }
    }

    /** Whole numbers without a trailing {@code .0}. */
    static Object plain(double value) {
        return value == Math.rint(value) && Math.abs(value) < 1e15 ? (Object) (long) value : (Object) value;
    }
}
