package codes.castled.allium.portable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class NativePlatformPortableTest {

    @TempDir
    Path tempDir;

    @Test
    void afkActivityUsesPlayerActionsAndDoesNotCountTheToggleItself() {
        var now = new java.util.concurrent.atomic.AtomicLong(1_000);
        var sessions = new NativePlayerInfo.SessionState(now::get);
        var player = UUID.randomUUID();
        sessions.touchSession(player);
        var presence = sessions.afkPresence(player);
        assertFalse(presence.observeAction(now.get(), 3));
        now.set(5_000);
        assertEquals(4_000, presence.idleFor(now.get()));
        assertTrue(sessions.toggleAfk(player, "away"));
        presence.seedAction(4);
        now.set(6_000);
        assertFalse(presence.observeAction(now.get(), 4));
        assertEquals(1_000, presence.awayFor(now.get()));
        assertTrue(presence.observeAction(now.get(), 5));
        assertEquals(0, presence.idleFor(now.get()));
        assertFalse(sessions.isAfk(player));
        sessions.finishSession(player);
        assertEquals(0, sessions.afkPresence(player).idleFor(now.get()));
    }

    @Test
    void portableClassesTargetJava8() throws Exception {
        for (Class<?> type : new Class<?>[]{
                Homes.class, Warps.class, Spawns.class, NativeSettings.class,
                TeleportRequests.class, DirectMessages.class, UtilityMessages.class,
                NativeEconomy.class, NativeEconomyBackend.class, EconomyCraftBridge.class,
                AlliumEconomyApi.class, NativeWorth.class, NativePlayerInfo.class, NativeTextPages.class,
                NativeYaml.class, NativeConfig.class, NativeDiscordRelay.class,
                NativeModeration.class, NativeChatChannels.class, NativeRtp.class, NativeRtpRuntime.class,
                NativeText.class, NativeUsageTable.class, NativeHideConfig.class, NativePermissions.class
        }) {
            String res = type.getName().replace('.', '/') + ".class";
            try (InputStream in = type.getClassLoader().getResourceAsStream(res)) {
                assertNotNull(in, "Missing class " + res);
                DataInputStream data = new DataInputStream(in);
                assertEquals(0xCAFEBABE, data.readInt());
                data.readUnsignedShort();
                int major = data.readUnsignedShort();
                assertTrue(major <= 52, type.getSimpleName() + " must target Java 8 (<=52), got " + major);
            }
        }
    }

    @Test
    void warpsLifecyclePersistsAtomically() {
        Warps warps = new Warps(tempDir);
        List<String> replies = new ArrayList<>();
        Homes.Position shopPos = new Homes.Position("minecraft:overworld", 10.5, 64.0, -22.25, 90.0f, 15.0f);

        assertEquals(0, warps.set("bad name!", shopPos, replies::add));
        assertEquals(1, warps.set("Shop", shopPos, replies::add));
        assertEquals(List.of("shop"), warps.suggestions("sh"));

        AtomicReference<Homes.Position> moved = new AtomicReference<>();
        assertEquals(1, warps.visit("SHOP", dest -> {
            moved.set(dest);
            return true;
        }, replies::add));
        assertNotNull(moved.get());
        assertEquals("minecraft:overworld", moved.get().world);
        assertEquals(10.5, moved.get().x, 1e-6);
        assertEquals(-22.25, moved.get().z, 1e-6);

        assertEquals(1, warps.list(replies::add));
        assertTrue(replies.get(replies.size() - 1).contains("shop"));

        assertEquals(1, warps.delete("shop", replies::add));
        assertTrue(warps.suggestions("").isEmpty());
        assertEquals(0, warps.visit("shop", dest -> true, replies::add));
    }

    @Test
    void spawnsSaveAndFallbackToDefault() {
        Spawns spawns = new Spawns(tempDir);
        Homes.Position fallback = new Homes.Position("minecraft:overworld", 0.5, 64.0, 0.5, 0.0f, 0.0f);
        Homes.Position custom = new Homes.Position("minecraft:the_nether", 12.0, 70.0, 34.0, 180.0f, -5.0f);

        Homes.Position resolvedDefault = spawns.resolve(() -> fallback);
        assertEquals(fallback.world, resolvedDefault.world);

        List<String> replies = new ArrayList<>();
        assertEquals(1, spawns.set(custom, replies::add));
        AtomicReference<Homes.Position> moved = new AtomicReference<>();
        assertEquals(1, spawns.visit(() -> fallback, dest -> {
            moved.set(dest);
            return true;
        }, replies::add));
        assertEquals("minecraft:the_nether", moved.get().world);
        assertEquals(12.0, moved.get().x, 1e-6);
    }

    @Test
    void nativeSettingsAndIgnoresPersist() {
        NativeSettings settings = new NativeSettings(tempDir);
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        assertTrue(settings.get(alice, NativeSettings.Toggle.TPA));
        assertFalse(settings.get(alice, NativeSettings.Toggle.TP_AUTO));
        assertTrue(settings.get(alice, NativeSettings.Toggle.MSG));
        assertFalse(settings.get(alice, NativeSettings.Toggle.REPLY_LAST_RECIPIENT));

        assertTrue(settings.set(alice, NativeSettings.Toggle.TPA, false));
        assertTrue(settings.set(alice, NativeSettings.Toggle.TP_AUTO, true));
        assertTrue(settings.set(alice, NativeSettings.Toggle.MSG, false));
        assertTrue(settings.set(alice, NativeSettings.Toggle.REPLY_LAST_RECIPIENT, true));

        NativeSettings reloaded = new NativeSettings(tempDir);
        assertFalse(reloaded.get(alice, NativeSettings.Toggle.TPA));
        assertTrue(reloaded.get(alice, NativeSettings.Toggle.TP_AUTO));
        assertFalse(reloaded.get(alice, NativeSettings.Toggle.MSG));
        assertTrue(reloaded.get(alice, NativeSettings.Toggle.REPLY_LAST_RECIPIENT));

        assertTrue(reloaded.ignore(alice, bob, "Bob"));
        assertFalse(reloaded.ignore(alice, bob, "Bob"));
        assertTrue(reloaded.isIgnoring(alice, bob));
        assertEquals("Bob", reloaded.ignoredPlayers(alice).get(bob));
        assertTrue(reloaded.unignore(alice, bob));
        assertFalse(reloaded.isIgnoring(alice, bob));
    }

    @Test
    void teleportRequestsExpireAndDirectMessagesTrackReplyMode() {
        AtomicLong clock = new AtomicLong(1_000L);
        TeleportRequests tpa = new TeleportRequests(clock::get, 5_000L);
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID charlie = UUID.randomUUID();

        Homes.Position pos = new Homes.Position("minecraft:overworld", 1, 64, 2, 0, 0);
        tpa.recordBack(alice, pos);
        assertEquals(pos, tpa.backOf(alice));

        tpa.create(alice, bob, false);
        assertEquals(bob, tpa.cancelOutgoing(alice));
        assertNull(tpa.consumeIncoming(bob));

        tpa.create(alice, bob, true);
        clock.addAndGet(6_000L);
        assertNull(tpa.consumeIncoming(bob));

        tpa.create(alice, bob, true);
        TeleportRequests.Request active = tpa.consumeIncoming(bob);
        assertNotNull(active);
        assertTrue(active.here);
        assertEquals(alice, active.sender);

        DirectMessages dm = new DirectMessages();
        dm.recordExchange(alice, bob);
        dm.recordExchange(charlie, alice);
        assertEquals(charlie, dm.replyTarget(alice, false));
        assertEquals(bob, dm.replyTarget(alice, true));
        assertEquals(alice, dm.replyTarget(bob, false));
    }

    @Test
    void utilityMessagesFormatDepth() {
        assertTrue(UtilityMessages.depth(63, 63).contains("at sea level"));
        assertTrue(UtilityMessages.depth(70, 63).contains("7 block(s) above"));
        assertTrue(UtilityMessages.depth(50, 63).contains("13 block(s) below"));
    }

    @Test
    void nativeEconomyHandlesShorthandTransfersBaltopAndConfirmations() {
        assertEquals(new BigDecimal("1500.00"), NativeEconomy.parseAmount("$1.5k"));
        assertEquals(new BigDecimal("2000000.00"), NativeEconomy.parseAmount("2m"));
        assertNull(NativeEconomy.parseAmount("-5"));
        assertNull(NativeEconomy.parseAmount("not-a-number"));
        assertEquals("$1,500.00", NativeEconomy.format(new BigDecimal("1500")));

        NativeEconomy eco = new NativeEconomy(tempDir);
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        assertEquals(NativeEconomy.ZERO, eco.balance(alice));
        assertEquals(new BigDecimal("500.00"), eco.addBalance(alice, "Alice", new BigDecimal("500")));
        assertEquals(new BigDecimal("400.00"), eco.takeBalance(alice, "Alice", new BigDecimal("100")));
        assertNull(eco.takeBalance(alice, "Alice", new BigDecimal("999")));

        assertTrue(eco.transfer(alice, "Alice", bob, "Bob", new BigDecimal("150.25")));
        assertFalse(eco.transfer(alice, "Alice", bob, "Bob", new BigDecimal("1000")));

        NativeEconomy reloaded = new NativeEconomy(tempDir);
        assertEquals(new BigDecimal("249.75"), reloaded.balance(alice));
        assertEquals(new BigDecimal("150.25"), reloaded.balance(bob));
        assertEquals(bob, reloaded.findKnownId("bob"));
        assertEquals("Bob", reloaded.nameOf(bob));

        List<NativeEconomy.AccountEntry> top = reloaded.topAccounts();
        assertEquals(2, top.size());
        assertEquals(alice, top.get(0).id);
        assertEquals(bob, top.get(1).id);

        assertTrue(reloaded.acceptsPayments(bob));
        assertTrue(reloaded.setAcceptsPayments(bob, "Bob", false));
        assertFalse(reloaded.acceptsPayments(bob));

        assertFalse(reloaded.requiresPayConfirm(alice));
        assertTrue(reloaded.setRequiresPayConfirm(alice, "Alice", true));
        assertTrue(reloaded.requiresPayConfirm(alice));

        AtomicLong clock = new AtomicLong(1_000L);
        NativeEconomy.PendingConfirmations confirms = new NativeEconomy.PendingConfirmations(clock::get, 30_000L);
        assertFalse(confirms.confirmOrArm(alice, bob, new BigDecimal("50.00")));
        assertTrue(confirms.confirmOrArm(alice, bob, new BigDecimal("50.00")));
        assertFalse(confirms.confirmOrArm(alice, bob, new BigDecimal("50.00")));
        clock.addAndGet(31_000L);
        assertFalse(confirms.confirmOrArm(alice, bob, new BigDecimal("50.00")));

        assertEquals(NativeEconomy.ZERO, reloaded.resetBalance(alice, "Alice"));
        assertEquals(NativeEconomy.ZERO, reloaded.balance(alice));
    }

    @Test
    void vanillaTeleportAndWeatherUseConfiguredAlliumFeedback() throws Exception {
        var lang = java.nio.file.Files.createDirectories(tempDir.resolve("lang")).resolve("en_US.yml");
        java.nio.file.Files.writeString(lang, """
                teleport:
                  success: 'Arrived at {target}'
                  moved: 'Moved {player} to {target}'
                utility:
                  weather-set: '{world} now has {weather}'
                """);
        NativeConfig config = new NativeConfig(tempDir);
        java.util.function.UnaryOperator<String> unchanged = java.util.function.UnaryOperator.identity();
        String[] players = {"Alex", "Steve"};
        assertEquals("Arrived at Steve", NativeCommandFeedback.format(config,
                "commands.teleport.success.entity.single", players, "Alex", "overworld", unchanged));
        assertEquals("Moved Alex to Steve", NativeCommandFeedback.format(config,
                "commands.teleport.success.entity.single", players, "Console", "overworld", unchanged));
        assertEquals("overworld now has rain", NativeCommandFeedback.format(config,
                "commands.weather.set.rain", new String[0], "Alex", "overworld", unchanged));
        assertNull(NativeCommandFeedback.format(config, "commands.teleport.invalidPosition", new String[0],
                "Alex", "overworld", unchanged));
    }

    @Test
    void chatRendersLuckPermsDecorationsAndKeepsMessageTokensLiteral() throws Exception {
        java.nio.file.Files.writeString(tempDir.resolve("config.yml"), "chat:\n  channels:\n    list:\n"
                + "      default:\n        format: '<prefix><player>{suffix}: <message>'\n");
        NativeConfig config = new NativeConfig(tempDir);
        NativeChatChannels.RoutedMessage routed = new NativeChatChannels.RoutedMessage(
                NativeChatChannels.Channel.GLOBAL, "&c<suffix>", false);
        assertEquals("§6[Rank] Alex §b[Suffix]: &c<suffix>", NativeChatChannels.formatChat(
                config, routed, "Alex", "Alex", false, new NativePermissions.ChatMeta("&6[Rank] ", " &b[Suffix]")));
    }

    @Test
    void nativeWorthNormalizesIdsAndPersistsPrices() {
        assertEquals("minecraft:diamond", NativeWorth.normalizeItemId("diamond"));
        assertEquals("minecraft:diamond", NativeWorth.normalizeItemId("Minecraft:Diamond"));
        assertEquals("modid:custom_gem", NativeWorth.normalizeItemId("modid:custom_gem"));
        assertEquals("", NativeWorth.normalizeItemId("bad item!"));

        NativeWorth worth = new NativeWorth(tempDir);
        assertNull(worth.priceOf("diamond"));
        assertTrue(worth.setPrice("diamond", new BigDecimal("100.5")));
        assertEquals(new BigDecimal("100.50"), new NativeWorth(tempDir).priceOf("minecraft:diamond"));
        assertEquals(List.of("minecraft:diamond"), worth.suggestions("dia"));
        assertTrue(worth.setPrice("minecraft:diamond", BigDecimal.ZERO));
        assertNull(new NativeWorth(tempDir).priceOf("diamond"));
    }

    @Test
    void alliumEconomyApiInteroperatesWithExternalMods() {
        UUID alice = UUID.randomUUID();
        assertEquals(0L, AlliumEconomyApi.getWholeBalance(tempDir, alice));
        assertTrue(AlliumEconomyApi.depositWhole(tempDir, alice, "Alice", 250L));
        assertEquals(250L, AlliumEconomyApi.getWholeBalance(tempDir, alice));
        assertEquals(new BigDecimal("250.00"), AlliumEconomyApi.getBalance(tempDir, alice));
        assertFalse(AlliumEconomyApi.withdrawWhole(tempDir, alice, "Alice", 300L));
        assertTrue(AlliumEconomyApi.withdrawWhole(tempDir, alice, "Alice", 75L));
        assertEquals(175L, AlliumEconomyApi.getWholeBalance(tempDir, alice));
        assertEquals("$175.00", AlliumEconomyApi.formatWhole(175L));
    }

    public static final class FakeEcResult {
        private final boolean ok;
        FakeEcResult(boolean ok) { this.ok = ok; }
        public boolean successful() { return ok; }
    }

    public static final class FakeEcEntry {
        private final UUID id;
        private final long bal;
        FakeEcEntry(UUID id, long bal) { this.id = id; this.bal = bal; }
        public UUID playerId() { return id; }
        public long balance() { return bal; }
    }

    public static final class FakeEcBalances {
        final java.util.Map<UUID, Long> map = new java.util.HashMap<>();
        public long getBalance(UUID id) { return map.getOrDefault(id, 0L); }
        public FakeEcResult addMoney(UUID id, long amount) {
            if (amount <= 0) return new FakeEcResult(false);
            map.put(id, getBalance(id) + amount);
            return new FakeEcResult(true);
        }
        public FakeEcResult removeMoney(UUID id, long amount) {
            long cur = getBalance(id);
            if (amount <= 0 || cur < amount) return new FakeEcResult(false);
            map.put(id, cur - amount);
            return new FakeEcResult(true);
        }
        public FakeEcResult setMoney(UUID id, long amount) {
            if (amount < 0) return new FakeEcResult(false);
            map.put(id, amount);
            return new FakeEcResult(true);
        }
        public FakeEcResult pay(UUID from, UUID to, long amount) {
            if (!removeMoney(from, amount).successful()) return new FakeEcResult(false);
            addMoney(to, amount);
            return new FakeEcResult(true);
        }
    }

    public static final class FakeEcLeaderboard {
        private final FakeEcBalances balances;
        FakeEcLeaderboard(FakeEcBalances balances) { this.balances = balances; }
        public List<FakeEcEntry> getLeaderboardEntries(int limit) {
            List<FakeEcEntry> list = new ArrayList<>();
            for (var e : balances.map.entrySet()) list.add(new FakeEcEntry(e.getKey(), e.getValue()));
            list.sort((a, b) -> Long.compare(b.balance(), a.balance()));
            return list.subList(0, Math.min(limit, list.size()));
        }
    }

    public static final class FakeEcApi {
        final FakeEcBalances balances = new FakeEcBalances();
        final FakeEcLeaderboard leaderboard = new FakeEcLeaderboard(balances);
        public FakeEcBalances balances() { return balances; }
        public FakeEcLeaderboard leaderboard() { return leaderboard; }
        public String formatMoney(long amount) { return amount + " coins"; }
        public String formatMoneyChat(long amount) { return "$" + amount; }
    }

    @Test
    void economyCraftBridgeDelegatesAllOperations() {
        FakeEcApi fakeApi = new FakeEcApi();
        NativeEconomy cache = new NativeEconomy(tempDir);
        EconomyCraftBridge bridge = EconomyCraftBridge.wrap(fakeApi, cache);
        assertNotNull(bridge);
        assertEquals("EconomyCraft", bridge.providerName());
        assertFalse(bridge.supportsDecimals());

        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        assertEquals(new BigDecimal("500.00"), bridge.addBalance(alice, "Alice", new BigDecimal("500")));
        assertTrue(bridge.transfer(alice, "Alice", bob, "Bob", new BigDecimal("125")));
        assertEquals(new BigDecimal("375.00"), bridge.balance(alice));
        assertEquals(new BigDecimal("125.00"), bridge.balance(bob));
        assertEquals("$375", bridge.formatMoney(bridge.balance(alice)));

        List<NativeEconomy.AccountEntry> top = bridge.topAccounts();
        assertEquals(2, top.size());
        assertEquals("Alice", top.get(0).name);
        assertEquals("Bob", top.get(1).name);

        assertEquals(new BigDecimal("300.00"), bridge.takeBalance(alice, "Alice", new BigDecimal("75")));
        assertTrue(bridge.setBalance(bob, "Bob", new BigDecimal("50")));
        assertEquals(new BigDecimal("50.00"), bridge.balance(bob));
        assertEquals(NativeEconomy.ZERO, bridge.resetBalance(bob, "Bob"));
    }

    @Test
    void nativePlayerInfoPersistsMetadataNicknamesPlaytimeAfkAndMail() {
        AtomicLong clock = new AtomicLong(10_000L);
        NativePlayerInfo.SessionState sessions = new NativePlayerInfo.SessionState(clock::get);
        NativePlayerInfo info = new NativePlayerInfo(tempDir);
        UUID alice = UUID.randomUUID();
        Homes.Position pos = new Homes.Position("minecraft:overworld", 42.5, 65.0, -10.0, 0f, 0f);

        sessions.touchSession(alice);
        info.recordPresence(alice, "Alice", pos, clock.get());
        clock.addAndGet(5_000L);
        assertEquals(5_000L, sessions.currentSessionMillis(alice));
        long sessionMs = sessions.finishSession(alice);
        info.addPlaytime(alice, sessionMs);

        NativePlayerInfo reloaded = new NativePlayerInfo(tempDir);
        assertEquals(alice, reloaded.findKnownId("alice"));
        assertEquals("Alice", reloaded.nameOf(alice));
        assertEquals(10_000L, reloaded.lastSeenMillis(alice));
        assertEquals(5_000L, reloaded.savedPlaytimeMillis(alice));
        assertNotNull(reloaded.lastLocation(alice));
        assertEquals(42.5, reloaded.lastLocation(alice).x, 1e-6);

        // Nickname + color helpers
        assertTrue(reloaded.setNickname(alice, "Alice", "&dAli"));
        assertEquals("&dAli", new NativePlayerInfo(tempDir).nicknameOf(alice));
        assertEquals("Ali", NativePlayerInfo.stripColorCodes("&dAli"));
        assertEquals("\u00A7dAli", NativePlayerInfo.translateColorCodes("&dAli"));
        assertTrue(reloaded.setNickname(alice, "Alice", null));
        assertNull(new NativePlayerInfo(tempDir).nicknameOf(alice));

        // AFK toggle
        assertTrue(sessions.toggleAfk(alice, "brb"));
        assertTrue(sessions.isAfk(alice));
        assertEquals("brb", sessions.afkReason(alice));
        assertFalse(sessions.toggleAfk(alice, null));
        assertFalse(sessions.isAfk(alice));

        // Mail
        assertTrue(reloaded.sendMail(alice, "Bob", "Welcome back!"));
        assertTrue(reloaded.sendMail(alice, "Console", "Server notice"));
        List<String> mail = new NativePlayerInfo(tempDir).readMail(alice);
        assertEquals(2, mail.size());
        assertEquals("Bob: Welcome back!", mail.get(0));
        assertEquals("Console: Server notice", mail.get(1));
        assertEquals(2, reloaded.clearMail(alice));
        assertTrue(new NativePlayerInfo(tempDir).readMail(alice).isEmpty());

        assertEquals("1h 1m 5s", NativePlayerInfo.formatDuration(3_665_000L));
    }

    @Test
    void nativeTextPagesParseSectionsOverridesPaginationAndPlaceholders() throws Exception {
        NativeTextPages pages = new NativeTextPages(tempDir);

        // Default starter files are created lazily on first read
        NativeTextPages.Document defaultRules = pages.read("rules.txt", "Steve");
        assertNotNull(defaultRules);
        assertFalse(defaultRules.index().isEmpty());

        // Custom info.txt with comments, sections, aliases, and >9 lines for pagination
        StringBuilder sb = new StringBuilder();
        sb.append("## comment ignored\n");
        sb.append("Index line for {player}\n");
        sb.append("#vote,voting\n");
        for (int i = 1; i <= 11; i++) {
            sb.append("&aLine ").append(i).append("\n");
        }
        sb.append("\n");
        assertTrue(java.nio.file.Files.isRegularFile(tempDir.resolve("customtext").resolve("rules.txt")),
                "starter pages go into customtext/");
        java.nio.file.Files.writeString(tempDir.resolve("customtext").resolve("info.txt"), sb.toString());
        java.nio.file.Files.writeString(tempDir.resolve("customtext").resolve("info_steve.txt"), "Personal page for {displayname} on {server} ({online}/{max})\n");

        NativeTextPages.Document genericDoc = pages.read("info.txt", "Alex");
        assertNotNull(genericDoc);
        assertEquals(List.of("Index line for {player}"), genericDoc.index());
        assertEquals("vote", genericDoc.primaryName("voting"));
        assertEquals(11, genericDoc.section("voting").size());

        NativeTextPages.Page p1 = NativeTextPages.paginate(genericDoc.section("vote"), 1);
        NativeTextPages.Page p2 = NativeTextPages.paginate(genericDoc.section("vote"), 2);
        assertEquals(2, p1.pages);
        assertEquals(9, p1.lines.size());
        assertEquals(2, p2.lines.size());

        // Player-specific override for Steve
        NativeTextPages.Document steveDoc = pages.read("info.txt", "Steve");
        assertNotNull(steveDoc);
        String rendered = NativeTextPages.renderLine(
                "<hover:show_text:'hi'>" + steveDoc.index().get(0) + "</hover>",
                "Steve", "&dStevie", 5, 20, "Fabric");
        assertEquals("Personal page for \u00A7dStevie on Fabric (5/20)", rendered);

        // Broadcast rotation
        NativeTextPages.BroadcastState state = new NativeTextPages.BroadcastState();
        NativeYaml sequential = NativeYaml.empty();
        List<String> names = List.of("tip1", "tip2");
        assertEquals("tip1", state.next(sequential, names));
        assertEquals("tip2", state.next(sequential, names));
        assertEquals("tip1", state.next(sequential, names));
    }

    @Test
    void nativeTimedBroadcastsWaitAFullIntervalSkipMissedOnesAndRestartAfterAReload() {
        NativeYaml off = NativeYaml.parse(List.of("broadcasts:", "  enabled: false", "  interval-seconds: 60"));
        NativeYaml on = NativeYaml.parse(List.of("broadcasts:", "  enabled: true", "  interval-seconds: 60"));
        NativeYaml tooShort = NativeYaml.parse(List.of("broadcasts:", "  enabled: true", "  interval-seconds: 1"));
        long second = 1_000_000_000L;
        Object server = new Object();
        NativeTextPages.BroadcastState state = new NativeTextPages.BroadcastState();

        assertFalse(state.due(server, off, 0L));
        assertFalse(state.due(server, off, 3_600 * second), "off sends nothing");

        assertFalse(state.due(server, on, 0L), "the first tick only arms the schedule");
        assertFalse(state.due(server, on, 59 * second));
        assertTrue(state.due(server, on, 60 * second));
        assertFalse(state.due(server, on, 61 * second));
        assertTrue(state.due(server, on, 1_000 * second), "a long stall sends one broadcast, not every missed one");
        assertFalse(state.due(server, on, 1_001 * second));

        NativeYaml reloaded = NativeYaml.parse(List.of("broadcasts:", "  enabled: true", "  interval-seconds: 60"));
        assertFalse(state.due(server, reloaded, 2_000 * second), "a reload starts a fresh interval");
        assertTrue(state.due(server, reloaded, 2_060 * second));
        assertFalse(state.due(new Object(), reloaded, 2_120 * second), "a new server starts a fresh interval");

        NativeTextPages.BroadcastState clamped = new NativeTextPages.BroadcastState();
        assertFalse(clamped.due(server, tooShort, 0L));
        assertFalse(clamped.due(server, tooShort, 9 * second), "intervals below 10 seconds are raised to 10");
        assertTrue(clamped.due(server, tooShort, 10 * second));
    }

    @Test
    void nativeYamlAndConfigExtractDefaultsLoadLocaleAndPreserveEdits() throws Exception {
        Path pluginDir = tempDir.resolve("plugins").resolve("Allium");
        NativeConfig cfg = new NativeConfig(pluginDir);
        assertTrue(java.nio.file.Files.isRegularFile(pluginDir.resolve("config.yml")));
        assertTrue(java.nio.file.Files.isRegularFile(pluginDir.resolve("lang").resolve("en_US.yml")));
        assertEquals("en_US", cfg.activeLocale());

        // Write custom config and Spanish lang override, then reload without overwriting
        assertTrue(java.nio.file.Files.isRegularFile(pluginDir.resolve("modules").resolve("chat.yml")));
        assertTrue(java.nio.file.Files.isRegularFile(pluginDir.resolve("modules").resolve("moderation.yml")));
        java.nio.file.Files.writeString(pluginDir.resolve("config.yml"),
                "settings:\n"
                        + "  locale: es_ES\n");
        java.nio.file.Files.writeString(pluginDir.resolve("modules").resolve("chat.yml"),
                "chat:\n"
                        + "  channels:\n"
                        + "    enabled: true\n"
                        + "    local-channel:\n"
                        + "      radius: 150\n");
        java.nio.file.Files.writeString(pluginDir.resolve("modules").resolve("moderation.yml"),
                "discord:\n"
                        + "  channels:\n"
                        + "    moderation:\n"
                        + "      actions: [mute, warn, jail]\n"
                        + "      mentions:\n"
                        + "        - \"123456789012345678\"\n");
        java.nio.file.Files.writeString(pluginDir.resolve("lang").resolve("es_ES.yml"),
                "prefix: '&8[&dAlliumES&8]&r'\n"
                        + "core:\n"
                        + "  reload-success: '{prefix} &aRecargado para {user}!'\n");

        cfg.reload();
        assertEquals("es_ES", cfg.activeLocale());
        assertEquals(150, cfg.raw().getInt("chat.channels.local-channel.radius", 100));
        assertEquals(List.of("mute", "warn", "jail"), cfg.raw().getStringList("discord.channels.moderation.actions"));
        assertEquals(List.of("123456789012345678"), cfg.raw().getStringList("discord.channels.moderation.mentions"));
        String msg = cfg.format("core.reload-success", "fallback", "{user}", "Steve");
        assertTrue(msg.contains("\u00A7dAlliumES") && msg.contains("Recargado para Steve!"));

        // World subdirectory passed by external mods (e.g. GP3D) resolves sibling plugins/Allium
        Path worldDir = tempDir.resolve("world");
        java.nio.file.Files.createDirectories(worldDir);
        assertEquals(pluginDir.toAbsolutePath().normalize(), AlliumEconomyApi.resolveDataDirectory(worldDir));
    }

    @Test
    void nativeConfigMovesOldTextPagesIntoCustomtextAndExtractsTheRestThere() throws Exception {
        Path pluginDir = tempDir.resolve("plugins").resolve("Allium");
        java.nio.file.Files.createDirectories(pluginDir);
        java.nio.file.Files.writeString(pluginDir.resolve("motd.txt"), "Our own MOTD\n");
        java.nio.file.Files.writeString(pluginDir.resolve("customtext.txt"), "pre-1.0 custom\n");

        new NativeConfig(pluginDir);

        Path pages = pluginDir.resolve("customtext");
        assertEquals("Our own MOTD\n", java.nio.file.Files.readString(pages.resolve("motd.txt")));
        assertFalse(java.nio.file.Files.exists(pluginDir.resolve("motd.txt")));
        assertTrue(java.nio.file.Files.isRegularFile(pages.resolve("rules.txt")), "missing pages are extracted into customtext/");
        assertFalse(java.nio.file.Files.exists(pages.resolve("custom.txt")), "the old customtext.txt is kept as the custom page");
        assertFalse(java.nio.file.Files.exists(pluginDir.resolve("rules.txt")));
        NativeTextPages.Document custom = new NativeTextPages(pluginDir).read("custom.txt", null);
        assertEquals(List.of("pre-1.0 custom"), custom.index());
    }

    @Test
    void nativeModerationHandlesDurationsMutesJailsWarningsNotesAndSessionState() {
        assertEquals(0L, NativeModeration.parseDurationMillis("perm"));
        assertEquals(30_000L, NativeModeration.parseDurationMillis("30s"));
        assertEquals(3_600_000L + 600_000L, NativeModeration.parseDurationMillis("1h10m"));
        assertEquals(-1L, NativeModeration.parseDurationMillis("notaduration"));

        NativeModeration mod = new NativeModeration(tempDir);
        UUID bob = UUID.randomUUID();
        long t0 = 1_000_000L;

        // Mute lifecycle & auto-expiry
        assertTrue(mod.mute(bob, "Bob", "Staff", 60_000L, "Spam", t0));
        NativeModeration.MuteRecord active = mod.activeMute(bob, t0 + 10_000L);
        assertNotNull(active);
        assertEquals(50_000L, active.remainingMillis(t0 + 10_000L));
        assertNull(mod.activeMute(bob, t0 + 61_000L));

        assertTrue(mod.mute(bob, "Bob", "Staff", 0L, "Permanent mute", t0));
        assertTrue(mod.activeMute(bob, t0 + 999_999L).isPermanent());
        assertTrue(mod.unmute(bob));
        assertNull(mod.activeMute(bob, t0));

        // Jails & return location
        Homes.Position cell = new Homes.Position("minecraft:overworld", 0.5, 64.0, 0.5, 0f, 0f);
        Homes.Position before = new Homes.Position("minecraft:overworld", 120.5, 70.0, -40.5, 90f, 0f);
        assertTrue(mod.setJail("cell1", cell));
        assertEquals(List.of("cell1"), mod.jailNames());
        assertTrue(mod.jail(bob, "Bob", "cell1", "Staff", 120_000L, "Griefing", before, t0));
        assertEquals(1, mod.jailedPlayers(t0 + 1_000L).size());
        NativeModeration.JailRecord released = mod.unjail(bob);
        assertNotNull(released);
        assertEquals(120.5, released.returnPosition.x, 1e-6);
        assertTrue(mod.deleteJail("cell1"));

        // Warnings & notes
        assertNotNull(mod.addWarning(bob, "Staff", "First warning", t0));
        assertEquals(1, mod.warnings(bob).size());
        assertNotNull(mod.addNote(bob, "Staff", "Note 1", t0));
        assertNotNull(mod.addNote(bob, "Staff", "Note 2", t0 + 1000L));
        assertEquals(2, mod.notes(bob).size());
        assertTrue(mod.removeNote(bob, 1));
        assertEquals(1, mod.notes(bob).size());
        assertEquals("Note 2", mod.notes(bob).get(0).text);

        // Session freeze & vanish
        NativeModeration.SessionState session = new NativeModeration.SessionState();
        assertTrue(session.toggleFreeze(bob));
        assertTrue(session.isFrozen(bob));
        assertFalse(session.toggleFreeze(bob));
        assertTrue(session.toggleVanish(bob));
        assertTrue(session.isVanished(bob));
    }

    @Test
    void nativeChatChannelsAndDiscordPayloadsWork() {
        NativeConfig cfg = new NativeConfig(tempDir);
        NativeChatChannels channels = new NativeChatChannels(tempDir);
        UUID alice = UUID.randomUUID();

        assertEquals(NativeChatChannels.Channel.GLOBAL, channels.activeChannel(alice, cfg));
        assertTrue(channels.setActiveChannel(alice, NativeChatChannels.Channel.LOCAL));
        assertEquals(NativeChatChannels.Channel.LOCAL, new NativeChatChannels(tempDir).activeChannel(alice, cfg));

        // Shortcut prefixes
        NativeChatChannels.RoutedMessage staffMsg = NativeChatChannels.resolveOutgoing(
                NativeChatChannels.Channel.LOCAL, true, cfg, "#check player");
        assertEquals(NativeChatChannels.Channel.STAFF, staffMsg.channel);
        assertEquals("check player", staffMsg.message);

        NativeChatChannels.RoutedMessage nonStaffHash = NativeChatChannels.resolveOutgoing(
                NativeChatChannels.Channel.LOCAL, false, cfg, "#notstaff");
        assertEquals(NativeChatChannels.Channel.LOCAL, nonStaffHash.channel);

        NativeChatChannels.RoutedMessage shout = NativeChatChannels.resolveOutgoing(
                NativeChatChannels.Channel.LOCAL, false, cfg, ">hello everyone");
        assertEquals(NativeChatChannels.Channel.GLOBAL, shout.channel);
        assertEquals("hello everyone", shout.message);

        NativeChatChannels.RoutedMessage question = NativeChatChannels.resolveOutgoing(
                NativeChatChannels.Channel.LOCAL, false, cfg, "?how to claim");
        assertTrue(question.question);
        assertEquals("how to claim", question.message);

        // Message color codes are not translated for regular players, but are for staff
        String regular = NativeChatChannels.formatChat(cfg, shout, "Alice", "&dAli", false);
        assertTrue(regular.contains("\u00A7dAli"));
        String literalColor = NativeChatChannels.formatChat(cfg,
                new NativeChatChannels.RoutedMessage(NativeChatChannels.Channel.GLOBAL, "&cred", false),
                "Alice", "Alice", false);
        assertTrue(literalColor.contains("&cred"));

        // Discord webhook URL validation & JSON escaping
        assertTrue(NativeDiscordRelay.isAllowedWebhook("https://discord.com/api/webhooks/123/abc"));
        assertTrue(NativeDiscordRelay.isAllowedWebhook("http://127.0.0.1:8080/hook"));
        assertFalse(NativeDiscordRelay.isAllowedWebhook("http://example.com/hook"));
        assertFalse(NativeDiscordRelay.isAllowedWebhook(""));

        String chatJson = NativeDiscordRelay.buildChatPayload("Alice", "", "Hello \"world\"\n@everyone");
        assertTrue(chatJson.contains("\\\"world\\\"\\n@everyone"));
        assertTrue(chatJson.contains("\"allowed_mentions\":{\"parse\":[]}"));

        String embedJson = NativeDiscordRelay.buildEmbedPayload(
                NativeYaml.empty(), List.of("123456789012345678"), "Mute", "Muted Bob", 0xE74C3C);
        assertTrue(embedJson.contains("<@&123456789012345678>"));
        assertTrue(embedJson.contains("\"roles\":[\"123456789012345678\"]"));
    }
}
