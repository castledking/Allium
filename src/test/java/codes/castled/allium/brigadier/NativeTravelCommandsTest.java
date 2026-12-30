package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRtp;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.NativeSettings;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.TeleportRequests;
import codes.castled.allium.portable.Warps;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** /tpo, /tpohere, /tpall, /tpaall, /world and /warpinfo on the shared Fabric/NeoForge command layer. */
class NativeTravelCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    TeleportRequests teleports;
    NativeModeration.SessionState modState;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        teleports = new TeleportRequests();
        modState = new NativeModeration.SessionState();
        NativeCommands.register(dispatcher, platform, teleports, new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), modState, new NativeDiscordRelay(),
                new NativeRtpRuntime(), new NativeHide());
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private static Homes.Position at(String world, double x, double z) {
        return new Homes.Position(world, x, 64, z, 0F, 0F);
    }

    private static String last(TestPlatform.Player player) {
        List<String> text = player.text();
        return text.isEmpty() ? "" : text.get(text.size() - 1);
    }

    @Test
    void staffTeleportsAreForOperatorsOnly() {
        TestPlatform.Player member = platform.join("Member", false);
        for (String label : List.of("tpo", "tpohere", "tpall", "tpaall", "world", "warpinfo")) {
            assertNotNull(dispatcher.getRoot().getChild(label), label + " is registered");
            assertFalse(dispatcher.getRoot().getChild(label).canUse(member.source()), label + " needs an operator");
            assertNotNull(dispatcher.getRoot().getChild("allium:" + label), "allium:" + label);
        }
    }

    @Test
    void targetedBackUsesTheTargetsHistoryAndSuppressesTheTargetsNotice() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        Homes.Position previous = at("minecraft:overworld", -12, 45);
        Homes.Position origin = alex.position;
        teleports.recordBack(alex.id, previous);
        assertThrows(CommandSyntaxException.class, () -> run(alex, "back Admin"));

        assertEquals(1, run(admin, "return Alex -s"));
        assertEquals(previous, alex.position);
        assertEquals(origin, teleports.backOf(alex.id));
        assertEquals(List.of(), alex.text());
        assertTrue(last(admin).contains("Alex"));

        assertEquals(1, run(alex, "back"));
        assertEquals(origin, alex.position);
        assertTrue(last(alex).contains("your previous location"));
    }

    @Test
    void backReturnsFromDefaultAndStaffSetSpawnAcrossDimensions() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player member = platform.join("Member", false);
        platform.reachableWorlds.add("minecraft:the_nether");
        Homes.Position origin = at("minecraft:the_nether", 8, 12);
        Homes.Position defaultSpawn = at("minecraft:overworld", -35, 68);
        member.position = origin;
        platform.spawn = defaultSpawn;

        assertEquals(1, run(member, "spawn"));
        assertEquals(defaultSpawn, member.position);
        assertEquals(1, run(member, "back"));
        assertEquals(origin, member.position);

        admin.position = at("minecraft:overworld", 100, 120);
        assertEquals(1, run(admin, "setspawn"));
        assertEquals(1, run(admin, "spawn Member"));
        assertEquals(admin.position.encode(), member.position.encode());
        assertEquals(1, run(member, "back"));
        assertEquals(origin, member.position);
    }

    @Test
    void vanillaTpRedirectUsesFuzzyNamesWithItsExistingPermissionCheck() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player member = platform.join("mrnasty2345", false);
        var vanilla = new CommandDispatcher<TestPlatform.Source>();
        platform.dispatcher = vanilla;
        var teleport = vanilla.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("teleport")
                .requires(platform::isGamemaster)
                .then(RequiredArgumentBuilder.<TestPlatform.Source, String>argument("destination", StringArgumentType.word())
                        .executes(context -> {
                            String name = StringArgumentType.getString(context, "destination");
                            if (!member.name.equals(name)) {
                                throw new SimpleCommandExceptionType(new LiteralMessage("No such entity")).create();
                            }
                            context.getSource().player.position = member.position;
                            return 1;
                        })));
        vanilla.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("tp")
                .requires(platform::isGamemaster).redirect(teleport));
        NativeCommands.register(vanilla, platform);

        member.position = at("minecraft:overworld", 40, 80);
        assertEquals(1, vanilla.execute("tp mr", admin.source()));
        assertEquals(member.position, admin.position);
        assertEquals(1, vanilla.execute("teleport mrnatsy2345", admin.source()));
        assertThrows(CommandSyntaxException.class, () -> vanilla.execute("tp nowhere", admin.source()));
        assertThrows(CommandSyntaxException.class, () -> vanilla.execute("tp mr", member.source()));

        Files.writeString(folder.resolve("config.yml"), "disabled-commands: [teleport]\n");
        assertEquals(1, vanilla.execute("core reload", admin.source()));
        assertThrows(CommandSyntaxException.class, () -> vanilla.execute("tp mr", admin.source()));
        assertEquals(1, vanilla.execute("tp mrnasty2345", admin.source()));
        assertThrows(CommandSyntaxException.class, () -> vanilla.execute("tp mrnasty2345", member.source()));
    }

    @Test
    void vanillaTimeAndWeatherKeepTheirPermittedFormsAndGainShortcuts() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player member = platform.join("Member", false);
        var vanilla = new CommandDispatcher<TestPlatform.Source>();
        platform.dispatcher = vanilla;
        vanilla.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("time").requires(platform::isGamemaster)
                .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("query")
                        .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("daytime").executes(context -> 42)))
                .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("set")
                        .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("night").executes(context -> 13000))));
        vanilla.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("weather").requires(platform::isGamemaster)
                .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("clear").executes(context -> 1))
                .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("rain").executes(context -> 2)
                        .then(RequiredArgumentBuilder.<TestPlatform.Source, Integer>argument("duration", IntegerArgumentType.integer())
                                .executes(context -> IntegerArgumentType.getInteger(context, "duration")))));
        NativeCommands.register(vanilla, platform);

        assertEquals(42, vanilla.execute("time", admin.source()));
        assertEquals(42, vanilla.execute("time query daytime", admin.source()));
        assertEquals(13000, vanilla.execute("time night", admin.source()));
        assertEquals(1, vanilla.execute("weather sun", admin.source()));
        assertEquals(27, vanilla.execute("weather storm 27", admin.source()));
        assertEquals(27, vanilla.execute("weather rain 27", admin.source()));
        assertThrows(CommandSyntaxException.class, () -> vanilla.execute("time", member.source()));
        assertThrows(CommandSyntaxException.class, () -> vanilla.execute("weather sun", member.source()));

        var parsedWeather = vanilla.parse("weather storm 27", admin.source());
        Files.writeString(folder.resolve("config.yml"), "disabled-commands: [time, /ALLIUM:SKY, gm]\n");
        assertEquals(1, vanilla.execute("core reload", admin.source()));
        for (String cmd : List.of("time", "time night", "weather sun", "weather storm 27", "allium:rain", "sun",
                "clearweather", "thunder", "gmc", "allium:survivalmode")) {
            assertThrows(CommandSyntaxException.class, () -> vanilla.execute(cmd, admin.source()), cmd);
        }
        assertThrows(CommandSyntaxException.class, () -> vanilla.execute(parsedWeather));
        assertEquals(13000, vanilla.execute("time set night", admin.source()));
        assertEquals(27, vanilla.execute("weather rain 27", admin.source()));

        Files.writeString(folder.resolve("config.yml"), "disabled-commands: []\n");
        assertEquals(1, vanilla.execute("core reload", admin.source()));
        assertEquals(27, vanilla.execute(parsedWeather));
        assertEquals(13000, vanilla.execute("time night", admin.source()));
    }

    @Test
    void timeShortcutsUseTheNewerWorldClockCommandTree() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        var clock = new CommandDispatcher<TestPlatform.Source>();
        platform.dispatcher = clock;
        clock.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("time").requires(platform::isGamemaster)
                .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("query")
                        .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("time").executes(context -> 150)))
                .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("set")
                        .then(RequiredArgumentBuilder.<TestPlatform.Source, Integer>argument("time", IntegerArgumentType.integer())
                                .executes(context -> IntegerArgumentType.getInteger(context, "time")))));
        NativeCommands.register(clock, platform);
        assertEquals(150, clock.execute("time", admin.source()));
        assertEquals(18000, clock.execute("time midnight", admin.source()));
    }

    @Test
    void tpoIgnoresTeleportTogglesAndRecordsBack() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        alex.position = at("minecraft:overworld", 100, 200);
        new NativeSettings(folder).set(alex.id, NativeSettings.Toggle.TPA, false);
        Homes.Position before = admin.position;

        assertEquals(1, run(admin, "tpo Alex"));
        assertEquals(100, admin.position.x);
        assertEquals(before, teleports.backOf(admin.id));
        assertEquals("Teleported to Alex.", last(admin).replaceFirst("^.*?Teleported", "Teleported"));
    }

    @Test
    void tpoMovesOnePlayerToAnotherAndTellsTheSender() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        TestPlatform.Player sam = platform.join("Sam", false);
        sam.position = at("minecraft:overworld", -30, 12);

        assertEquals(1, run(admin, "tpo Alex Sam"));
        assertEquals(-30, alex.position.x);
        assertTrue(last(alex).contains("Teleported to Sam"), alex.text().toString());
        assertTrue(last(admin).contains("Teleported Alex to Sam"), admin.text().toString());

        assertEquals(0, run(admin, "tpo Sam Sam"));
        assertTrue(last(admin).contains("can't be teleported to themselves"), admin.text().toString());
    }

    @Test
    void tpohereBringsAPlayerToTheSender() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        admin.position = at("minecraft:overworld", 7, 7);
        TestPlatform.Player alex = platform.join("Alex", false);

        assertEquals(1, run(admin, "tpohere Alex"));
        assertEquals(7, alex.position.x);
        assertTrue(last(admin).contains("Teleported Alex to you"), admin.text().toString());
    }

    @Test
    void tpallMovesEveryoneElseAndCountsThem() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        admin.position = at("minecraft:overworld", 50, 50);
        TestPlatform.Player alex = platform.join("Alex", false);
        TestPlatform.Player sam = platform.join("Sam", false);
        sam.position = at("minecraft:the_nether", 0, 0); // a world the platform cannot reach is skipped
        platform.reachableWorlds.add("minecraft:the_nether");

        assertEquals(2, run(admin, "tpall"));
        assertEquals(50, alex.position.x);
        assertEquals(50, sam.position.x);
        assertTrue(last(admin).contains("Teleported 2 player(s) to Admin"), admin.text().toString());

        assertEquals(2, run(admin, "tpall Alex"), "the named anchor stays; the sender goes too");
        assertTrue(admin.text().stream().anyMatch(l -> l.contains("Teleported to Alex")), admin.text().toString());
        assertTrue(last(admin).contains("Teleported 2 player(s) to Alex"), admin.text().toString());
    }

    @Test
    void tpallWithNobodyElseSaysSo() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        assertEquals(0, run(admin, "tpall"));
        assertTrue(last(admin).contains("No other online players"), admin.text().toString());
    }

    @Test
    void acceptedTpaProjectsTheLatestAnchorDownToTheFirstSurfaceAndKeepsBack() throws Exception {
        var traveller = platform.join("Travels", false);
        var anchor = platform.join("Anchor", false);
        var previous = traveller.position;
        assertEquals(1, run(traveller, "tpa Anchor"));
        platform.reachableWorlds.add("minecraft:the_end");
        anchor.position = new Homes.Position("minecraft:the_end", 8.6, 150.5, -1.65, 42, -15);
        platform.requestSurface = (x, y, z, box) -> y == 80 ? 0.5 : y == 63 || y == 187 ? 1 : 0;
        assertEquals(1, run(anchor, "tpaccept"));
        assertEquals(new Homes.Position("minecraft:the_end", 8.6, 80.5, -1.65, 42, -15).encode(), traveller.position.encode());
        assertEquals(150.5, anchor.position.y);
        assertSame(previous, teleports.backOf(traveller.id));
        assertNull(teleports.backOf(anchor.id));
        assertEquals(1, traveller.requestResets);
        assertEquals(0, anchor.requestResets);
    }

    @Test
    void tpahereAndAutomaticRequestsMoveOnlyTheTravellerAndClearTheirFall() throws Exception {
        var traveller = platform.join("Travels", false);
        var anchor = platform.join("Anchor", false);
        anchor.position = new Homes.Position("minecraft:overworld", -2.5, 500, 1.5, 90, 12);
        platform.requestSurface = (x, y, z, box) -> y == -64 ? 1 : 0;
        assertEquals(1, run(anchor, "tpahere Travels"));
        assertEquals(1, run(traveller, "tpyes"));
        assertEquals(-63, traveller.position.y);
        var settings = new NativeSettings(folder);
        assertTrue(settings.set(traveller.id, NativeSettings.Toggle.TP_AUTO, true));
        assertTrue(settings.set(anchor.id, NativeSettings.Toggle.TP_AUTO, true));
        platform.requestSurface = (x, y, z, box) -> y == 70 ? 1 : 0;
        assertEquals(1, run(anchor, "tpahere Travels"));
        assertEquals(71, traveller.position.y);
        anchor.position = at("minecraft:overworld", 4.3, 10.5);
        platform.requestSurface = (x, y, z, box) -> y == 63 ? 1 : 0;
        assertEquals(1, run(traveller, "tpa Anchor"));
        assertEquals(anchor.position.encode(), traveller.position.encode());
        assertEquals(3, traveller.requestResets);
        assertEquals(0, anchor.requestResets);
    }

    @Test
    void rejectedRequestsDoNotTunnelThroughHazardsOrOverwriteBackOrClearAnExistingFall() throws Exception {
        var traveller = platform.join("Travels", false);
        var anchor = platform.join("Anchor", true);
        anchor.position = new Homes.Position("minecraft:overworld", 5.5, 120, 5.5, 0, 0);
        var previous = at("minecraft:overworld", 33, 44);
        var origin = traveller.position;
        teleports.recordBack(traveller.id, previous);
        platform.requestSurface = (x, y, z, box) -> y == 90 ? Double.NaN : y == 60 ? 1 : 0;
        assertEquals(1, run(anchor, "tpahere Travels"));
        assertEquals(0, run(traveller, "tpaccept"));
        assertTrue(last(traveller).contains("No safe destination"));
        assertTrue(last(anchor).contains("No safe destination"));
        platform.requestSurface = (x, y, z, box) -> 0;
        assertEquals(1, run(traveller, "tpa Anchor"));
        assertEquals(0, run(anchor, "tpaccept"));
        assertSame(origin, traveller.position);
        assertSame(previous, teleports.backOf(traveller.id));
        assertEquals(0, traveller.requestResets);
        assertEquals(1, run(anchor, "tphere Travels"));
        assertSame(anchor.position, traveller.position, "staff commands preserve the requested height");
        assertEquals(0, traveller.requestResets);
    }

    @Test
    void tpaallAsksEveryoneWhoAcceptsRequests() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        admin.position = new Homes.Position("minecraft:overworld", 9, 140, 9, 0, 0);
        TestPlatform.Player asked = platform.join("Asked", false);
        TestPlatform.Player closed = platform.join("Closed", false);
        TestPlatform.Player auto = platform.join("Auto", false);
        TestPlatform.Player hidden = platform.join("Hidden", true);
        NativeSettings settings = new NativeSettings(folder);
        settings.set(closed.id, NativeSettings.Toggle.TPA, false);
        settings.set(auto.id, NativeSettings.Toggle.TP_AUTO, true);
        modState.toggleVanish(hidden.id);

        assertEquals(2, run(admin, "tpaall"));
        assertTrue(last(admin).contains("to 2 player(s)"), admin.text().toString());
        assertTrue(last(asked).contains("Admin wants you to teleport to them"), asked.text().toString());
        assertTrue(closed.text().isEmpty(), "players with requests off are skipped");
        assertTrue(hidden.text().isEmpty(), "vanished players are skipped");
        assertEquals(9, auto.position.x, "auto-accepting players come straight away");

        assertEquals(1, run(asked, "tpaccept"));
        assertEquals(9, asked.position.x);
        assertEquals(64, asked.position.y);
        assertEquals(64, auto.position.y);
    }

    @Test
    void worldListsWorldsAndSendsPlayersToASafeSpotAtTheSpawn() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player alex = platform.join("Alex", false);
        platform.spawn = at("minecraft:overworld", 3.5, 4.5);
        Island end = new Island("minecraft:the_end", 0, 0, 6, 60);
        platform.worlds.put("minecraft:overworld", new Island("minecraft:overworld", 0, 0, 1000, 63));
        platform.worlds.put("minecraft:the_end", end);
        platform.spawnColumns.put("minecraft:the_end", new int[]{20, 0}); // off the island: searched inward
        platform.reachableWorlds.add("minecraft:the_end");

        assertEquals(1, run(admin, "world"));
        assertTrue(last(admin).contains("Available worlds: overworld, the_end"), admin.text().toString());

        assertEquals(0, run(admin, "world mars"));
        assertTrue(last(admin).contains("World mars not found"), admin.text().toString());

        assertEquals(1, run(admin, "world end Alex"));
        assertEquals("minecraft:the_end", alex.position.world);
        assertTrue(Math.abs(alex.position.x) <= 6.5 && alex.position.y == 61, "on the island: " + alex.position.encode());
        assertTrue(last(alex).contains("Teleported to world the_end"), alex.text().toString());
        assertTrue(last(admin).contains("Sent Alex to world the_end"), admin.text().toString());

        assertEquals(1, run(admin, "world world"));
        assertEquals(3.5, admin.position.x, "the spawn world uses the vanilla spawn");
    }

    @Test
    void worldWithNoSafeSpotRefuses() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        platform.worlds.put("minecraft:the_end", new Island("minecraft:the_end", 0, 0, 2, 60));
        platform.spawnColumns.put("minecraft:the_end", new int[]{500, 500});
        platform.reachableWorlds.add("minecraft:the_end");
        Homes.Position before = admin.position;

        assertEquals(0, run(admin, "world the_end"));
        assertEquals(before, admin.position);
        assertTrue(last(admin).contains("No safe destination"), admin.text().toString());
    }

    @Test
    void warpinfoShowsTheSavedWarp() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        new Warps(folder).set("Market", new Homes.Position("minecraft:overworld", 10.25, 70, -4.5, 90F, 12.5F), s -> { });

        assertEquals(1, run(admin, "warpinfo market"));
        assertTrue(last(admin).contains("Warp market: overworld (10.3, 70.0, -4.5), facing 90.0/12.5, permission none"), admin.text().toString());

        assertEquals(0, run(admin, "warpinfo nowhere"));
        assertTrue(last(admin).contains("Warp nowhere not found"), admin.text().toString());
    }

    @Test
    void tpofflineGoesWhereAPlayerLoggedOut() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        java.util.UUID gone = java.util.UUID.randomUUID();
        new codes.castled.allium.portable.NativePlayerInfo(folder).recordPresence(gone, "Gone",
                at("minecraft:overworld", -77, 88), System.currentTimeMillis());

        assertEquals(1, run(admin, "otp gone"));
        assertEquals(-77, admin.position.x);
        assertTrue(last(admin).contains("Teleported to Gone's last saved logout location"), admin.text().toString());

        assertEquals(0, run(admin, "tpoffline Nobody"));
        assertTrue(last(admin).contains("No saved offline location"), admin.text().toString());

        TestPlatform.Player alex = platform.join("Alex", false);
        alex.position = at("minecraft:overworld", 5, 5);
        assertEquals(1, run(admin, "tpoffline alex"), "an online player is joined where they stand");
        assertEquals(5, admin.position.x);
        assertFalse(dispatcher.getRoot().getChild("tpoffline").canUse(alex.source()), "operators only");
    }

    @Test
    void safeSpotNearSearchesOutwardAndStaysInsideTheBorder() {
        Island island = new Island("minecraft:the_end", 40, 0, 3, 50);
        Homes.Position spot = NativeRtp.safeSpotNear(island, 30, 0, 16, 45F);
        assertNotNull(spot);
        assertEquals(37.5, spot.x, "the nearest island column to x=30");
        assertEquals(51, spot.y);
        assertEquals(45F, spot.yaw);
        assertNull(NativeRtp.safeSpotNear(island, 30, 0, 5, 0F), "out of reach");

        island.border = 20; // the island lies outside a 20-block border around 0, 0
        assertNull(NativeRtp.safeSpotNear(island, 30, 0, 16, 0F));
    }

    /** End stone within {@code radius} columns of {@code (cx, cz)} up to {@code ground}; the void elsewhere. */
    static final class Island implements NativeRtp.World {
        final String id;
        final int cx, cz, radius, ground;
        double border = 60_000_000;

        Island(String id, int cx, int cz, int radius, int ground) {
            this.id = id;
            this.cx = cx;
            this.cz = cz;
            this.radius = radius;
            this.ground = ground;
        }

        private boolean land(int x, int z) {
            return Math.abs(x - cx) <= radius && Math.abs(z - cz) <= radius;
        }

        private boolean solid(int x, int y, int z) {
            return land(x, z) && y <= ground && y > 0;
        }

        @Override public String id() { return id; }
        @Override public boolean hasCeiling() { return false; }
        @Override public int minY() { return 0; }
        @Override public int maxY() { return 255; }
        @Override public double borderCenterX() { return 0; }
        @Override public double borderCenterZ() { return 0; }
        @Override public double borderSize() { return border; }
        @Override public void loadChunk(int chunkX, int chunkZ) { }
        @Override public int surfaceY(int x, int z) { return land(x, z) ? ground : -1; }
        @Override public String blockId(int x, int y, int z) { return solid(x, y, z) ? "minecraft:end_stone" : "minecraft:air"; }
        @Override public boolean sturdyTop(int x, int y, int z) { return solid(x, y, z); }
        @Override public boolean open(int x, int y, int z) { return !solid(x, y, z); }
        @Override public String biome(int x, int y, int z) { return "minecraft:the_end"; }
    }
}
