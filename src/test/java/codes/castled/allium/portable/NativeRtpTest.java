package codes.castled.allium.portable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class NativeRtpTest {
    @TempDir
    Path folder;

    // -- YAML ------------------------------------------------------------------------------------

    @Test
    void yamlSectionsKeepDottedKeysInlineMapsAndLists() {
        NativeYaml yaml = NativeYaml.parse(Arrays.asList(
                "# header",
                "portals:",
                "  west.gate:",
                "    world: 'minecraft:overworld'",
                "    from: {x: -2, y: 64, z: 10}",
                "    to:",
                "      x: 2",
                "      y: 68",
                "      z: 10",
                "avoid-blocks:",
                "  - WATER",
                "  - '*_LEAVES'",
                "locations: {}"));
        NativeYaml.Section gate = yaml.root().section("portals").section("west.gate");
        assertNotNull(gate);
        assertEquals("minecraft:overworld", gate.getString("world", null));
        assertEquals("-2", gate.section("from").getString("x", null));
        assertEquals("68", gate.section("to").getString("y", null));
        assertEquals(Arrays.asList("WATER", "*_LEAVES"), yaml.root().getStringList("avoid-blocks"));
        assertTrue(yaml.root().section("locations").keys().isEmpty());
        // The flat view still reads inline maps.
        assertEquals("10", yaml.getString("portals.west.gate.from.z", null));
    }

    @Test
    void replacingATopLevelSectionKeepsEveryOtherLineAndComment() {
        List<String> lines = Arrays.asList(
                "# Top comment",
                "find-attempts: 24",
                "",
                "# Portals below",
                "portals: {}",
                "",
                "# About locations",
                "locations:",
                "  wild:",
                "    world: world");
        Map<String, Object> portal = new HashMap<String, Object>();
        portal.put("world", "minecraft:overworld");
        Map<String, Object> section = new java.util.LinkedHashMap<String, Object>();
        section.put("spawn", portal);
        List<String> out = NativeYaml.replaceTopLevel(lines, "portals", section);
        assertEquals(Arrays.asList(
                "# Top comment",
                "find-attempts: 24",
                "",
                "# Portals below",
                "portals:",
                "  spawn:",
                "    world: 'minecraft:overworld'",
                "",
                "# About locations",
                "locations:",
                "  wild:",
                "    world: world"), out);
        List<String> appended = NativeYaml.replaceTopLevel(Arrays.asList("a: 1"), "portals",
                new java.util.LinkedHashMap<String, Object>());
        assertEquals(Arrays.asList("a: 1", "", "portals: {}"), appended);
    }

    // -- Settings --------------------------------------------------------------------------------

    @Test
    void theShippedRtpYmlReadsOnNativeServers() throws Exception {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("modules/rtp.yml")) {
            assertNotNull(in, "rtp.yml is on the test classpath");
            Path file = folder.resolve("rtp.yml");
            Files.copy(in, file);
            NativeRtp.Settings settings = NativeRtp.Settings.read(NativeYaml.load(file),
                    NativeYaml.parse(Arrays.asList("teleport:", "  cooldowns:", "    rtp: 300")));
            assertEquals("{world}", settings.defaultLocation);
            assertEquals(24, settings.findAttempts);
            assertEquals(300, settings.cooldownSeconds);
            assertEquals(5, settings.portalCooldownSeconds);
            assertTrue(settings.excludedBiomes.contains("ocean"));
            assertTrue(settings.avoidBlocks.contains("*_LEAVES"));
            assertTrue(settings.portals.isEmpty());
            assertEquals(0, settings.cost.signum());
        }
    }

    @Test
    void worldsMatchByIdPathOrBukkitName() {
        List<String> worlds = Arrays.asList("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end", "mod:mining");
        assertEquals("minecraft:overworld", NativeRtp.matchWorld("world", worlds));
        assertEquals("minecraft:the_nether", NativeRtp.matchWorld("world_nether", worlds));
        assertEquals("minecraft:the_nether", NativeRtp.matchWorld("the_nether", worlds));
        assertEquals("minecraft:the_end", NativeRtp.matchWorld("MINECRAFT:THE_END", worlds));
        assertEquals("mod:mining", NativeRtp.matchWorld("mining", worlds));
        assertNull(NativeRtp.matchWorld("wild", worlds));
        assertTrue(NativeRtp.sameWorld("world", "minecraft:overworld"));
    }

    @Test
    void invalidSettingsSayWhatIsWrong() {
        IllegalArgumentException range = assertThrows(IllegalArgumentException.class, () -> NativeRtp.Settings.read(
                NativeYaml.parse(Arrays.asList("locations:", "  wild:", "    min-range: 500", "    max-range: 100")), null));
        assertTrue(range.getMessage().contains("max-range"), range.getMessage());
        IllegalArgumentException portal = assertThrows(IllegalArgumentException.class, () -> NativeRtp.Settings.read(
                NativeYaml.parse(Arrays.asList("portals:", "  gate:", "    world: world", "    from: {x: 1, y: 2}",
                        "    to: {x: 1, y: 2, z: 3}")), null));
        assertTrue(portal.getMessage().contains("from.z"), portal.getMessage());
    }

    // -- Searching -------------------------------------------------------------------------------

    @Test
    void attemptsLandOnSolidGroundInsideTheRingAndBorder() {
        FlatWorld world = new FlatWorld("minecraft:overworld", 64);
        NativeRtp.Settings settings = settings("locations:", "  wild:", "    world: world", "    center: {x: 1000, z: -1000}",
                "    min-range: 100", "    max-range: 200", "    shape: circle");
        NativeRtp.Area area = settings.locations.get("wild");
        Random random = new Random(7);
        for (int i = 0; i < 200; i++) {
            Homes.Position spot = NativeRtp.attempt(world, area, settings, random);
            assertNotNull(spot);
            assertEquals(65.0, spot.y);
            double distance = Math.hypot(spot.x - 1000, spot.z + 1000);
            assertTrue(distance >= 99 && distance <= 201, "distance " + distance);
        }
        assertFalse(world.loaded.isEmpty());
    }

    @Test
    void waterExcludedBiomesAndTheBorderAreRefused() {
        NativeRtp.Settings settings = settings("excluded-biomes: [ocean]", "avoid-blocks: [WATER, '*_LEAVES']");
        FlatWorld water = new FlatWorld("minecraft:overworld", 62);
        water.floor = "minecraft:water";
        water.sturdy = false;
        assertNull(NativeRtp.evaluate(water, 0, 0, NativeRtp.Area.of("minecraft:overworld"), settings, 0F));
        FlatWorld ocean = new FlatWorld("minecraft:overworld", 40);
        ocean.biome = "minecraft:ocean";
        assertNull(NativeRtp.evaluate(ocean, 0, 0, NativeRtp.Area.of("minecraft:overworld"), settings, 0F));
        FlatWorld leaves = new FlatWorld("minecraft:overworld", 70);
        leaves.floor = "minecraft:oak_leaves";
        assertNull(NativeRtp.evaluate(leaves, 0, 0, NativeRtp.Area.of("minecraft:overworld"), settings, 0F));
        FlatWorld tiny = new FlatWorld("minecraft:overworld", 64);
        tiny.border = 10;
        assertNull(NativeRtp.attempt(tiny, NativeRtp.Area.of("minecraft:overworld"), settings, new Random(1)));
    }

    @Test
    void aWorldWithARoofIsSearchedUpwardBelowIt() {
        FlatWorld nether = new FlatWorld("minecraft:the_nether", 127);
        nether.ceiling = true;
        nether.cave = 70; // a cave floor at 70, open above it up to 72
        Homes.Position spot = NativeRtp.evaluate(nether, 5, 5, NativeRtp.Area.of("minecraft:the_nether"), settings(), 0F);
        assertNotNull(spot);
        assertEquals(71.0, spot.y);
    }

    // -- Runtime ---------------------------------------------------------------------------------

    @Test
    void rtpSearchesOverTicksThenTeleportsAndStartsTheCooldown() throws Exception {
        Files.write(folder.resolve("rtp.yml"), Arrays.asList("find-attempts: 4"), StandardCharsets.UTF_8);
        AtomicLong now = new AtomicLong(1_000_000L);
        NativeRtpRuntime rtp = new NativeRtpRuntime(new Random(3), now::get);
        Host host = new Host(folder);
        Player alex = host.join("Alex", "minecraft:overworld", 0, 64, 0);
        List<String> replies = new ArrayList<String>();

        assertTrue(rtp.request(host, alex, null, message -> replies.add(plain(message.text)), true));
        assertTrue(host.told(alex).get(0).contains("Looking for a safe spot in"));
        assertTrue(rtp.searching(alex.id));
        assertFalse(rtp.request(host, alex, null, message -> replies.add(plain(message.text)), true));
        assertTrue(replies.get(0).contains("Already looking"), replies.toString());

        rtp.tick(host, host.online());
        assertFalse(rtp.searching(alex.id));
        assertEquals(1, host.teleports.size());
        assertEquals("minecraft:overworld", alex.at.world);
        assertEquals(65.0, alex.at.y);
        assertTrue(last(host.told(alex)).contains("Teleported to"), host.told(alex).toString());

        replies.clear();
        now.addAndGet(10_000L);
        assertFalse(rtp.request(host, alex, null, message -> replies.add(plain(message.text)), true));
        assertTrue(replies.get(0).contains("290s"), replies.toString());
        // Staff and the console are not held to the cooldown.
        assertTrue(rtp.request(host, alex, "world", message -> replies.add(plain(message.text)), false));
    }

    @Test
    void theCostIsHeldDuringTheSearchAndGivenBackWhenNoSpotIsFound() throws Exception {
        Files.write(folder.resolve("rtp.yml"), Arrays.asList("find-attempts: 3", "cost: '25'"), StandardCharsets.UTF_8);
        NativeRtpRuntime rtp = new NativeRtpRuntime(new Random(1), System::currentTimeMillis);
        Host host = new Host(folder);
        host.waterEverywhere = true;
        Player alex = host.join("Alex", "minecraft:overworld", 0, 64, 0);
        host.economy.setBalance(alex.id, "Alex", new BigDecimal("30.00"));

        assertTrue(rtp.request(host, alex, null, message -> { }, true));
        assertEquals(new BigDecimal("5.00"), host.economy.balance(alex.id));
        for (int i = 0; i < 3; i++) rtp.tick(host, host.online());
        assertFalse(rtp.searching(alex.id));
        assertTrue(host.teleports.isEmpty());
        assertEquals(new BigDecimal("30.00"), host.economy.balance(alex.id));
        assertTrue(last(host.told(alex)).contains("No safe spot was found after 3 tries"), host.told(alex).toString());

        host.economy.setBalance(alex.id, "Alex", new BigDecimal("10.00"));
        List<String> replies = new ArrayList<String>();
        assertFalse(rtp.request(host, alex, null, message -> replies.add(plain(message.text)), true));
        assertTrue(replies.get(0).contains("you cannot afford it"), replies.toString());
    }

    @Test
    void walkingIntoAPortalSendsThePlayerButTeleportingIntoItDoesNot() throws Exception {
        Files.write(folder.resolve("rtp.yml"), Arrays.asList(
                "portal-cooldown: 5",
                "locations:",
                "  wild:",
                "    world: world",
                "    center: {x: 5000, z: 5000}",
                "    max-range: 50",
                "portals:",
                "  gate:",
                "    world: world",
                "    from: {x: 0, y: 64, z: 0}",
                "    to: {x: 1, y: 66, z: 0}",
                "    location: wild"), StandardCharsets.UTF_8);
        AtomicLong now = new AtomicLong(1_000_000L);
        NativeRtpRuntime rtp = new NativeRtpRuntime(new Random(5), now::get);
        Host host = new Host(folder);
        Player alex = host.join("Alex", "minecraft:overworld", 0.5, 64, -1.5);

        rtp.tick(host, host.online()); // first sight
        alex.at = new Homes.Position("minecraft:overworld", 0.5, 64, 0.5, 0, 0); // one step in
        rtp.tick(host, host.online()); // fires, and makes the first try
        assertEquals(1, host.teleports.size(), host.told(alex).toString());
        assertTrue(Math.abs(alex.at.x - 5000) <= 51 && Math.abs(alex.at.z - 5000) <= 51);

        // Teleported straight back into the portal: no trigger.
        alex.at = new Homes.Position("minecraft:overworld", 0.5, 64, 0.5, 0, 0);
        rtp.tick(host, host.online());
        rtp.tick(host, host.online());
        assertEquals(1, host.teleports.size());

        // Stepping out and back in within the portal cooldown is refused with a wait.
        alex.at = new Homes.Position("minecraft:overworld", 0.5, 64, -0.5, 0, 0);
        rtp.tick(host, host.online());
        alex.at = new Homes.Position("minecraft:overworld", 0.5, 64, 0.5, 0, 0);
        now.addAndGet(2_000L);
        rtp.tick(host, host.online());
        assertEquals(1, host.teleports.size());
        assertTrue(last(host.told(alex)).contains("Wait 3s"), host.told(alex).toString());
    }

    @Test
    void portalsAndLocationsAreEditedInPlace() throws Exception {
        Path former = folder.resolve("rtp.yml");
        Files.write(former, Arrays.asList("# Keep me", "find-attempts: 24", "", "# Portals", "portals: {}"),
                StandardCharsets.UTF_8);
        NativeRtpRuntime rtp = new NativeRtpRuntime(new Random(), System::currentTimeMillis);
        Host host = new Host(folder);
        Path file = folder.resolve("modules/rtp.yml");
        assertFalse(Files.exists(former));
        Player admin = host.join("Admin", "minecraft:overworld", 10.2, 70, 20.7);
        List<String> replies = new ArrayList<String>();

        rtp.mark(host, admin, true, new int[]{4, 64, 9});
        assertFalse(rtp.createPortal(host, admin, "gate", null));
        assertTrue(last(host.told(admin)).contains("Mark both corners"));
        rtp.mark(host, admin, false, null); // the block stood in
        assertTrue(last(host.told(admin)).contains("Both corners are set"));
        assertTrue(rtp.createPortal(host, admin, "West.Gate", "the_nether"), host.told(admin).toString());
        assertTrue(last(host.told(admin)).contains("(588 blocks)"), host.told(admin).toString());

        List<String> written = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals("# Keep me", written.get(0));
        assertTrue(written.contains("  west.gate:"), written.toString());
        assertTrue(written.contains("    from: {x: 4, y: 64, z: 9}"), written.toString());
        assertTrue(written.contains("    to: {x: 10, y: 70, z: 20}"), written.toString());
        assertTrue(rtp.portalNames(host).contains("west.gate"));

        assertTrue(rtp.set(host, message -> replies.add(plain(message.text)), admin.at, "wild", "center", null));
        assertTrue(rtp.set(host, message -> replies.add(plain(message.text)), admin.at, "wild", "maxrange", "2500"));
        assertFalse(rtp.set(host, message -> replies.add(plain(message.text)), admin.at, "wild", "minrange", "3000"));
        assertTrue(last(replies).contains("max-range"), replies.toString());
        NativeRtp.Area wild = rtp.settings(host).locations.get("wild");
        assertEquals(10.5, wild.centerX);
        assertEquals(20.5, wild.centerZ);
        assertEquals(2500.0, wild.maxRange);
        assertEquals("minecraft:overworld", wild.world);

        assertTrue(rtp.removePortal(host, message -> replies.add(plain(message.text)), "WEST.GATE"));
        assertTrue(rtp.set(host, message -> replies.add(plain(message.text)), null, "wild", "remove", null));
        assertTrue(rtp.settings(host).portals.isEmpty());
        assertTrue(rtp.settings(host).locations.isEmpty());
        assertEquals("# Keep me", Files.readAllLines(file, StandardCharsets.UTF_8).get(0));
    }

    @Test
    void leavingEndsTheSearchAndGivesTheMoneyBack() throws Exception {
        Files.write(folder.resolve("rtp.yml"), Arrays.asList("cost: '5'"), StandardCharsets.UTF_8);
        NativeRtpRuntime rtp = new NativeRtpRuntime(new Random(), System::currentTimeMillis);
        Host host = new Host(folder);
        Player alex = host.join("Alex", "minecraft:overworld", 0, 64, 0);
        host.economy.setBalance(alex.id, "Alex", new BigDecimal("5.00"));
        assertTrue(rtp.request(host, alex, null, message -> { }, true));
        assertEquals(0, host.economy.balance(alex.id).signum());
        rtp.quit(host, alex.id);
        assertFalse(rtp.searching(alex.id));
        assertEquals(new BigDecimal("5.00"), host.economy.balance(alex.id));
    }

    // -- Fakes -----------------------------------------------------------------------------------

    private static NativeRtp.Settings settings(String... lines) {
        return NativeRtp.Settings.read(NativeYaml.parse(Arrays.asList(lines)), null);
    }

    static String plain(String text) {
        return text == null ? "" : text.replaceAll("\u00a7.", "");
    }

    private static String last(List<String> values) {
        return values.isEmpty() ? "" : values.get(values.size() - 1);
    }

    /** Solid ground up to {@code ground}, air above, or a roofed world with one cave floor. */
    static final class FlatWorld implements NativeRtp.World {
        final String id;
        final int ground;
        final List<Long> loaded = new ArrayList<Long>();
        String floor = "minecraft:grass_block";
        String biome = "minecraft:plains";
        boolean sturdy = true;
        boolean ceiling;
        int cave = Integer.MIN_VALUE;
        double border = 60_000_000;

        FlatWorld(String id, int ground) {
            this.id = id;
            this.ground = ground;
        }

        private boolean solid(int y) {
            if (ceiling) return y <= cave || y > cave + 2;
            return y <= ground;
        }

        @Override public String id() { return id; }
        @Override public boolean hasCeiling() { return ceiling; }
        @Override public int minY() { return ceiling ? 0 : -64; }
        @Override public int maxY() { return ceiling ? 255 : 319; }
        @Override public double borderCenterX() { return 0; }
        @Override public double borderCenterZ() { return 0; }
        @Override public double borderSize() { return border; }
        @Override public void loadChunk(int chunkX, int chunkZ) { loaded.add(((long) chunkX << 32) ^ chunkZ); }
        @Override public int surfaceY(int x, int z) { return ground; }
        @Override public String blockId(int x, int y, int z) { return solid(y) ? (y == ground ? floor : "minecraft:stone") : "minecraft:air"; }
        @Override public boolean sturdyTop(int x, int y, int z) { return solid(y) && (y != ground || sturdy); }
        @Override public boolean open(int x, int y, int z) { return !solid(y); }
        @Override public String biome(int x, int y, int z) { return biome; }
    }

    static final class Player {
        final UUID id = UUID.randomUUID();
        final String name;
        Homes.Position at;

        Player(String name, Homes.Position at) {
            this.name = name;
            this.at = at;
        }
    }

    static final class Host implements NativeRtpRuntime.Host<Player> {
        final Path folder;
        final NativeConfig config;
        final NativeEconomy economy;
        final List<Player> players = new ArrayList<Player>();
        final Map<UUID, List<String>> messages = new HashMap<UUID, List<String>>();
        final List<Homes.Position> teleports = new ArrayList<Homes.Position>();
        boolean waterEverywhere;

        Host(Path folder) {
            this.folder = folder;
            this.config = new NativeConfig(folder);
            this.economy = new NativeEconomy(folder);
        }

        Player join(String name, String world, double x, double y, double z) {
            Player player = new Player(name, new Homes.Position(world, x, y, z, 0, 0));
            players.add(player);
            return player;
        }

        Collection<Player> online() {
            return players;
        }

        List<String> told(Player player) {
            List<String> lines = messages.get(player.id);
            return lines == null ? new ArrayList<String>() : lines;
        }

        @Override public UUID id(Player player) { return player.id; }
        @Override public String name(Player player) { return player.name; }
        @Override public Homes.Position position(Player player) { return player.at; }

        @Override
        public Collection<String> worldIds() {
            return Arrays.asList("minecraft:overworld", "minecraft:the_nether");
        }

        @Override
        public NativeRtp.World world(String id) {
            if (!worldIds().contains(id)) return null;
            FlatWorld world = new FlatWorld(id, 64);
            if (waterEverywhere) {
                world.floor = "minecraft:water";
                world.sturdy = false;
            }
            if (id.equals("minecraft:the_nether")) {
                world.ceiling = true;
                world.cave = 40;
            }
            return world;
        }

        @Override
        public boolean teleport(Player player, Homes.Position destination) {
            teleports.add(destination);
            player.at = destination;
            return true;
        }

        @Override public boolean isStaff(Player player) { return false; }
        @Override public boolean mayTravel(Player player) { return true; }

        @Override
        public void tell(Player player, NativeConfig.Message message) {
            List<String> lines = messages.get(player.id);
            if (lines == null) {
                lines = new ArrayList<String>();
                messages.put(player.id, lines);
            }
            lines.add(plain(message.text));
        }

        @Override public NativeConfig config() { return config; }
        @Override public NativeEconomyBackend economy() { return economy; }
        @Override public Path dataDirectory() { return folder; }
    }
}
