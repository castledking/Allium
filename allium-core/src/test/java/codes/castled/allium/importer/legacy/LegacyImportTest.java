package codes.castled.allium.importer.legacy;

import codes.castled.allium.importer.ImportLedger;
import codes.castled.allium.importer.legacy.LegacyDestinationApplier.Result;
import codes.castled.allium.importer.legacy.LegacyDestinationPlan.Destination;
import codes.castled.allium.importer.legacy.LegacyDestinationPlan.Domain;
import codes.castled.allium.importer.legacy.LegacyDestinationPlan.Record;
import codes.castled.allium.importer.legacy.LegacyDestinationPlan.ResolvedWorld;
import codes.castled.allium.importer.legacy.LegacyDestinationPlan.Status;
import codes.castled.allium.storage.ConnectionSource;
import codes.castled.allium.storage.SqlDialect;
import codes.castled.allium.teleport.SavedLocation;
import codes.castled.allium.teleport.TeleportRepository;
import codes.castled.allium.travel.TravelRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static codes.castled.allium.importer.legacy.LegacyFixtures.OWNER_A;
import static codes.castled.allium.importer.legacy.LegacyFixtures.OWNER_B;
import static org.junit.jupiter.api.Assertions.*;

class LegacyImportTest {

    static final UUID WORLD = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    static final LegacyDestinationPlan.Worlds WORLDS = name -> name.equals("world") ? Optional.of(new ResolvedWorld(WORLD, "world")) : Optional.empty();

    @TempDir
    Path dir;

    LegacyAlliumSnapshot snapshot() throws Exception {
        Path db = LegacyFixtures.create(dir.resolve("legacy-" + UUID.randomUUID()));
        try (Connection c = LegacyFixtures.open(db)) {
            return LegacyAlliumReader.read(c);
        }
    }

    @Test
    void readsTheNewestRowOfEachHomeAndLogoutAndReportsTheRest() throws Exception {
        LegacyAlliumSnapshot s = snapshot();
        assertTrue(s.h2Version().contains("2.1.214"), s.h2Version());
        var base = s.homes().stream().filter(h -> h.owner().equals(OWNER_A) && h.name().equals("base")).toList();
        assertEquals(1, base.size(), "one candidate per owner and exact name");
        assertEquals(20, base.get(0).point().x(), "the newest timestamp wins");
        assertEquals(1, s.supersededHomes().size());
        assertEquals(1, s.unnamedHomes(), "a HOME row without a name is counted, never imported");
        assertEquals(7, s.homes().size());
        assertEquals(2, s.logouts().size());
        assertEquals(101, s.logouts().stream().filter(l -> l.owner().equals(OWNER_A)).findFirst().orElseThrow().point().x());
        assertEquals(1, s.supersededLogouts());
        assertEquals(Map.of("DEATH", 1L), s.otherLocationTypes());
        assertEquals(3, s.warps().size());
        assertEquals(Boolean.FALSE, s.warps().stream().filter(w -> w.name().equals("shop")).findFirst().orElseThrow().isPublic());
        assertEquals(2, s.maxHomes().size());
        assertTrue(s.notes().contains("legacy schema version 9"), s.notes().toString());
    }

    @Test
    void theDriverComesFromAJarAndOnlyACopyIsOpened() throws Exception {
        Path db = LegacyFixtures.create(dir.resolve("legacy"));
        String before = LegacyH2Source.sha256(db);
        Path h2 = Path.of(Class.forName("org.h2.Driver").getProtectionDomain().getCodeSource().getLocation().toURI());
        Path notH2 = Files.writeString(dir.resolve("readme.jar"), "not a jar");
        try (LegacyH2Source source = LegacyH2Source.load(List.of(notH2, h2)).orElseThrow()) {
            assertEquals("org.h2.Driver", source.driverClass());
            var copy = LegacyH2Source.snapshot(db, dir.resolve("run/source.mv.db"));
            assertEquals(before, copy.sha256());
            try (Connection c = source.openReadOnly(copy.copy())) {
                assertEquals(7, LegacyAlliumReader.read(c).homes().size());
                assertThrows(java.sql.SQLException.class, () -> c.createStatement().execute("DELETE FROM warps"), "the copy is read-only");
            }
            // H2 keeps the creating user: any other login is refused, with the reason spelled out.
            var refused = assertThrows(java.sql.SQLException.class, () -> source.openReadOnly(copy.copy(), "", ""));
            assertEquals(28000, refused.getErrorCode());
            assertTrue(refused.getMessage().contains("refused user ''") && refused.getMessage().contains("legacy-allium.yml"), refused.getMessage());
        }
        assertEquals(before, LegacyH2Source.sha256(db), "the original file is untouched");
        assertTrue(LegacyH2Source.load(List.of(notH2)).isEmpty());
    }

    @Test
    void planBlocksWhatDoesNotFitAndNeverGuesses() throws Exception {
        LegacyDestinationPlan plan = LegacyDestinationPlan.build(snapshot(), WORLDS, Destination.empty());
        Map<String, Record> homes = byKey(plan, Domain.HOME);
        assertEquals(Status.IMPORT, homes.get(OWNER_A + "/base").status());
        assertEquals(20, homes.get(OWNER_A + "/base").location().x());
        assertEquals(Status.IMPORT, homes.get(OWNER_A + "/farm").status(), "names are lowercased");
        assertEquals(Status.BLOCKED, homes.get(OWNER_A + "/my home").status());
        assertTrue(homes.get(OWNER_A + "/nether").reason().contains("world_nether"), "an unknown world is never replaced");
        assertTrue(plan.records().stream().filter(r -> r.key().equals(OWNER_B + "/base")).allMatch(r -> r.status() == Status.BLOCKED
                && r.reason().contains("all become 'base'")), "two legacy spellings of one name block both");
        assertEquals(Status.BLOCKED, homes.get("not-a-uuid/home").status());
        assertTrue(plan.records().stream().anyMatch(r -> r.status() == Status.SKIPPED && r.reason().startsWith("superseded")));
        Map<String, Record> warps = byKey(plan, Domain.WARP);
        assertEquals(Status.IMPORT, warps.get("spawn").status());
        assertEquals(Status.IMPORT, warps.get("shop").status());
        assertEquals(Status.BLOCKED, warps.get("bad warp").status());
        assertEquals(2, plan.counts(Domain.LOGOUT).get(Status.IMPORT));
        assertEquals(1, plan.overrides().size(), "a -1 limit meant 'use permissions' and is not an override");
        assertEquals(plan.sha256(), LegacyDestinationPlan.build(snapshot(), WORLDS, Destination.empty()).sha256(), "the plan hash is stable");
    }

    @Test
    void applyWritesDestinationsAndLedgerTogetherAndReplaysAsNoOps() throws Exception {
        ConnectionSource db = LegacyFixtures.sqlite(dir);
        TravelRepository travel = new TravelRepository(db, SqlDialect.SQLITE, () -> 1L);
        TeleportRepository teleports = new TeleportRepository(db, SqlDialect.SQLITE, () -> 1L);
        ImportLedger ledger = new ImportLedger(db, SqlDialect.SQLITE, () -> 42L);
        travel.migrate();
        teleports.migrate();
        ledger.migrate();
        UUID a = UUID.fromString(OWNER_A), b = UUID.fromString(OWNER_B);
        // Before the import: a different "shop" warp, and B already logged out on this server.
        SavedLocation elsewhere = new SavedLocation(WORLD, "world", 7, 7, 7, 0, 0);
        assertEquals(TravelRepository.MutationResult.CREATED, travel.createWarp("shop", elsewhere));
        teleports.save(b, "logout", elsewhere);

        LegacyAlliumSnapshot s = snapshot();
        LegacyDestinationPlan plan = LegacyDestinationPlan.build(s, WORLDS, destination(travel, teleports, ledger));
        assertEquals(Status.CONFLICT, byKey(plan, Domain.WARP).get("shop").status(), "a different warp of that name is kept");
        assertEquals(Status.SKIPPED, byKey(plan, Domain.LOGOUT).get(OWNER_B).status(), "this server's logout position is newer");

        var outcomes = LegacyDestinationApplier.apply(plan, "run-1", ledger, travel, teleports);
        var counts = LegacyDestinationApplier.counts(outcomes);
        assertEquals(4, counts.get(Result.APPLIED), counts.toString()); // a/base, a/farm, spawn, a's logout
        assertEquals(new SavedLocation(WORLD, "world", 20, 65, 20, 12.5f, -3), travel.homes(a).get("base"));
        assertEquals(30, travel.homes(a).get("farm").x());
        assertEquals(0.5, travel.warps().get("spawn").x());
        assertEquals(elsewhere, travel.warps().get("shop"), "the conflicting warp is untouched");
        assertEquals(101, teleports.load(a, "logout").orElseThrow().x());
        assertEquals(elsewhere, teleports.load(b, "logout").orElseThrow());
        assertEquals(4, ledger.hashes(LegacyDestinationPlan.SOURCE).size());

        // A second dry run sees the ledger: everything already imported is REPLAYED, nothing to write.
        LegacyDestinationPlan again = LegacyDestinationPlan.build(s, WORLDS, destination(travel, teleports, ledger));
        assertEquals(4, again.records().stream().filter(r -> r.status() == Status.REPLAYED).count());
        assertEquals(0, again.records().stream().filter(r -> r.status() == Status.IMPORT).count());
        assertNotEquals(plan.sha256(), again.sha256());
        var replayedPlan = LegacyDestinationApplier.counts(LegacyDestinationApplier.apply(again, "run-2", ledger, travel, teleports));
        assertEquals(0, replayedPlan.get(Result.APPLIED));
        assertEquals(4, replayedPlan.get(Result.REPLAYED));
        // Applying the first plan twice is still a no-op: the ledger is checked inside the transaction.
        var replay = LegacyDestinationApplier.counts(LegacyDestinationApplier.apply(plan, "run-3", ledger, travel, teleports));
        assertEquals(0, replay.get(Result.APPLIED));
        assertEquals(4, replay.get(Result.REPLAYED));
        assertEquals(2, travel.homes(a).size());
    }

    @Test
    void anIdenticalExistingHomeIsAdoptedIntoTheLedger() throws Exception {
        ConnectionSource db = LegacyFixtures.sqlite(dir);
        TravelRepository travel = new TravelRepository(db, SqlDialect.SQLITE, () -> 1L);
        TeleportRepository teleports = new TeleportRepository(db, SqlDialect.SQLITE, () -> 1L);
        ImportLedger ledger = new ImportLedger(db, SqlDialect.SQLITE, () -> 42L);
        travel.migrate();
        teleports.migrate();
        ledger.migrate();
        UUID a = UUID.fromString(OWNER_A);
        travel.createHome(a, "farm", new SavedLocation(WORLD, "world", 30, 70, -30, 12.5f, -3), 1);
        LegacyDestinationPlan plan = LegacyDestinationPlan.build(snapshot(), WORLDS, destination(travel, teleports, ledger));
        assertEquals(Status.PRESENT, byKey(plan, Domain.HOME).get(OWNER_A + "/farm").status());
        var counts = LegacyDestinationApplier.counts(LegacyDestinationApplier.apply(plan, "run-1", ledger, travel, teleports));
        assertEquals(1, counts.get(Result.ADOPTED));
        assertTrue(ledger.hashes(LegacyDestinationPlan.SOURCE).containsKey("home:" + OWNER_A + "/farm"));
    }

    @Test
    void historicalBalancesNotesTextMailAndReadOnlyInventoryInspection(@TempDir Path dir) throws Exception {
        UUID alice = UUID.fromString(OWNER_A);
        UUID bob = UUID.fromString(OWNER_B);
        UUID staff = UUID.randomUUID();
        long now = 1_800_000_000_000L;

        // Build a real legacy H2 database containing balances, notes, text mail, plus serialized gift/inventory blobs.
        Path h2Base = dir.resolve("sfcore");
        try (var c = DriverManager.getConnection("jdbc:h2:" + h2Base.toAbsolutePath() + ";MODE=MySQL", "sa", "");
             var st = c.createStatement()) {
            st.executeUpdate("CREATE TABLE player_balances (uuid VARCHAR(36) PRIMARY KEY, balance DECIMAL(20,2) NOT NULL)");
            st.executeUpdate("CREATE TABLE player_notes (id INT AUTO_INCREMENT PRIMARY KEY, player_uuid VARCHAR(36) NOT NULL, "
                    + "staff_uuid VARCHAR(36), note TEXT NOT NULL, created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
            st.executeUpdate("CREATE TABLE mail_messages (id INT AUTO_INCREMENT PRIMARY KEY, recipient VARCHAR(36) NOT NULL, "
                    + "sender VARCHAR(36) NOT NULL, sender_name VARCHAR(36) NOT NULL, message TEXT NOT NULL, "
                    + "sent_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP, is_read BOOLEAN DEFAULT FALSE)");
            st.executeUpdate("CREATE TABLE mail_gifts (id INT AUTO_INCREMENT PRIMARY KEY, sender VARCHAR(36) NOT NULL, "
                    + "sender_name VARCHAR(36) NOT NULL, recipient VARCHAR(36) NOT NULL, items LONGTEXT NOT NULL, is_claimed BOOLEAN DEFAULT FALSE)");
            st.executeUpdate("CREATE TABLE inventory_snapshots (id BIGINT AUTO_INCREMENT PRIMARY KEY, player_uuid VARCHAR(36) NOT NULL)");

            st.executeUpdate("INSERT INTO player_balances VALUES ('" + alice + "', 2500.75)");
            st.executeUpdate("INSERT INTO player_balances VALUES ('" + bob + "', 500.00)");
            st.executeUpdate("INSERT INTO player_notes (player_uuid, staff_uuid, note, created_at) VALUES "
                    + "('" + alice + "', '" + staff + "', 'Warned for griefing near spawn', TIMESTAMP '2026-05-01 12:00:00')");
            st.executeUpdate("INSERT INTO mail_messages (recipient, sender, sender_name, message, sent_time, is_read) VALUES "
                    + "('" + alice + "', '" + bob + "', 'Bob', 'Meet me at spawn!', TIMESTAMP '2026-05-02 15:30:00', FALSE)");
            st.executeUpdate("INSERT INTO mail_gifts (sender, sender_name, recipient, items, is_claimed) VALUES "
                    + "('" + bob + "', 'Bob', '" + alice + "', 'serialized-blob', FALSE)");
            st.executeUpdate("INSERT INTO inventory_snapshots (player_uuid) VALUES ('" + alice + "')");
        }

        LegacyAlliumSnapshot snapshot;
        try (var c = DriverManager.getConnection("jdbc:h2:" + h2Base.toAbsolutePath() + ";ACCESS_MODE_DATA=r;IFEXISTS=TRUE;MODE=MySQL", "sa", "")) {
            snapshot = LegacyAlliumReader.read(c);
        }
        assertEquals(2, snapshot.balances().size());
        assertEquals(1, snapshot.staffNotes().size());
        assertEquals(1, snapshot.mailMessages().size());
        assertEquals(1L, snapshot.historicalInventoryCounts().get("mail_gifts_total"));
        assertEquals(1L, snapshot.historicalInventoryCounts().get("mail_gifts_unclaimed"));
        assertEquals(1L, snapshot.historicalInventoryCounts().get("inventory_snapshots"));
        assertTrue(snapshot.notes().stream().anyMatch(n -> n.contains("read-only")));

        // Economy unavailable must block balance records during dry run.
        var noEconPlan = LegacyDestinationPlan.build(snapshot, name -> Optional.empty(), Destination.empty(), now, null);
        assertEquals(2L, noEconPlan.counts(Domain.BALANCE).get(Status.BLOCKED));
        assertEquals(1L, noEconPlan.counts(Domain.NOTE).get(Status.IMPORT));
        assertEquals(1L, noEconPlan.counts(Domain.MAIL).get(Status.IMPORT));

        // Destination SQLite database where Bob already has a different balance (must stay untouched as CONFLICT).
        ConnectionSource cs = () -> DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("allium.db"));
        var travel = new TravelRepository(cs, SqlDialect.SQLITE, () -> now);
        var teleports = new TeleportRepository(cs, SqlDialect.SQLITE, () -> now);
        var moderation = new codes.castled.allium.moderation.ModerationRepository(cs, SqlDialect.SQLITE, () -> now);
        var mail = new codes.castled.allium.mail.MailRepository(cs, SqlDialect.SQLITE, () -> now);
        var ledger = new ImportLedger(cs, SqlDialect.SQLITE, () -> now);
        travel.migrate();
        teleports.migrate();
        moderation.migrate();
        mail.migrate();
        ledger.migrate();
        var settings = codes.castled.allium.economy.EconomySettings.defaults();
        var economy = new codes.castled.allium.economy.EconomyEngine(cs, settings, (c, from, to) -> true);
        var openBob = economy.request(UUID.randomUUID(), "test", "bob-open",
                codes.castled.allium.economy.EconomyRequest.Kind.OPEN, "test", bob, null,
                settings.starting());
        assertInstanceOf(codes.castled.allium.economy.EconomyResult.Committed.class, economy.execute(openBob));

        Destination dest = new Destination(
                Map.of(), Map.of(), Map.of(),
                Map.of(bob, new LegacyDestinationPlan.ExistingAccount(settings.starting().minor(), 0L)),
                moderation.loadNoteFingerprints(),
                Set.of(),
                ledger.hashes(LegacyDestinationPlan.SOURCE)
        );
        var plan = LegacyDestinationPlan.build(snapshot, name -> Optional.empty(), dest, now, settings);
        assertEquals(1L, plan.counts(Domain.BALANCE).get(Status.IMPORT));
        assertEquals(1L, plan.counts(Domain.BALANCE).get(Status.CONFLICT));
        assertEquals(1L, plan.counts(Domain.NOTE).get(Status.IMPORT));
        assertEquals(1L, plan.counts(Domain.MAIL).get(Status.IMPORT));

        var targets = new LegacyDestinationApplier.Targets("srv-1", economy, travel, teleports, moderation, mail);
        var applied = LegacyDestinationApplier.apply(plan, "legacy-20261124-120000", ledger, targets);
        assertEquals(3L, LegacyDestinationApplier.counts(applied).get(Result.APPLIED));

        // Verify balances, notes, and text mail landed properly while Bob's existing balance stayed authoritative.
        var aliceBal = assertInstanceOf(codes.castled.allium.economy.EconomyResult.Found.class, economy.balance(alice));
        assertEquals(250_075L, aliceBal.book().minor());
        var bobBal = assertInstanceOf(codes.castled.allium.economy.EconomyResult.Found.class, economy.balance(bob));
        assertEquals(settings.starting().minor(), bobBal.book().minor());

        var aliceNotes = moderation.listNotes(alice, 10);
        assertEquals(1, aliceNotes.size());
        assertEquals("Warned for griefing near spawn", aliceNotes.get(0).reason());

        var aliceInbox = mail.mailbox(alice, now);
        assertEquals(1, aliceInbox.size());
        assertEquals("Meet me at spawn!", aliceInbox.get(0).body());
        assertEquals("Bob", aliceInbox.get(0).senderName());
        assertTrue(aliceInbox.get(0).unread());

        // Second apply must replay all 3 records idempotently without duplicating notes, mail, or balances.
        var replay = LegacyDestinationApplier.apply(plan, "legacy-20261124-120001", ledger, targets);
        assertEquals(0L, LegacyDestinationApplier.counts(replay).get(Result.APPLIED));
        assertEquals(3L, LegacyDestinationApplier.counts(replay).get(Result.REPLAYED));
        assertEquals(1, moderation.listNotes(alice, 10).size());
        assertEquals(1, mail.mailbox(alice, now).size());
    }

    @Test
    void startingBalancesOpenedBeforeTheImportAreReplacedKeepingWhatChangedSince(@TempDir Path dir) throws Exception {
        UUID untouched = UUID.fromString("00000000-0000-0000-0009-000007b10b88");
        UUID zero = UUID.randomUUID();
        UUID earned = UUID.randomUUID();
        UUID overspent = UUID.randomUUID();
        UUID named = UUID.randomUUID();
        long now = 1_800_000_000_000L;

        LegacyAlliumSnapshot snapshot;
        try (Connection legacy = DriverManager.getConnection("jdbc:sqlite::memory:");
             java.sql.Statement st = legacy.createStatement()) {
            st.execute("CREATE TABLE player_balances (uuid VARCHAR(36) PRIMARY KEY, balance DECIMAL(20,2) NOT NULL)");
            st.execute("CREATE TABLE player_data (uuid VARCHAR(36) PRIMARY KEY, name VARCHAR(16) NOT NULL, pvp_enabled BOOLEAN, last_seen_date TIMESTAMP)");
            st.execute("INSERT INTO player_balances VALUES ('" + untouched + "', 784089.50)");
            st.execute("INSERT INTO player_balances VALUES ('" + zero + "', 0.00)");
            st.execute("INSERT INTO player_balances VALUES ('" + earned + "', 150.00)");
            st.execute("INSERT INTO player_balances VALUES ('" + overspent + "', 0.00)");
            st.execute("INSERT INTO player_data VALUES ('" + untouched + "', '.Bedrock_One', NULL, NULL)");
            st.execute("INSERT INTO player_data VALUES ('" + zero + "', 'Zero', NULL, NULL)");
            st.execute("INSERT INTO player_data VALUES ('" + earned + "', 'not a name', NULL, NULL)");
            st.execute("INSERT INTO player_data VALUES ('" + named + "', 'OldName', NULL, NULL)");
            snapshot = LegacyAlliumReader.read(legacy);
        }
        assertEquals(4, snapshot.names().size());

        ConnectionSource cs = () -> DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("allium.db"));
        var travel = new TravelRepository(cs, SqlDialect.SQLITE, () -> now);
        var teleports = new TeleportRepository(cs, SqlDialect.SQLITE, () -> now);
        var ledger = new ImportLedger(cs, SqlDialect.SQLITE, () -> now);
        var names = new codes.castled.allium.naming.PlayerNameRepository(cs, SqlDialect.SQLITE, () -> now);
        travel.migrate();
        teleports.migrate();
        ledger.migrate();
        names.migrate();
        names.record(named, "NewName", now);
        var settings = codes.castled.allium.economy.EconomySettings.defaults();
        var economy = new codes.castled.allium.economy.EconomyEngine(cs, settings, (c, from, to) -> true);
        long start = settings.starting().minor();
        // A plugin had every known player's account opened with the starting balance before the import ran.
        for (UUID id : List.of(untouched, zero, earned, overspent)) {
            assertInstanceOf(codes.castled.allium.economy.EconomyResult.Committed.class, economy.execute(economy.request(
                    UUID.nameUUIDFromBytes(("Allium-OPEN:" + id).getBytes(java.nio.charset.StandardCharsets.US_ASCII)), "OPEN",
                    id.toString(), codes.castled.allium.economy.EconomyRequest.Kind.OPEN, "SYSTEM", id, null, settings.starting())));
        }
        // Since then one player earned 50 and one spent 80 of their starting balance.
        assertInstanceOf(codes.castled.allium.economy.EconomyResult.Committed.class, economy.execute(economy.request(UUID.randomUUID(),
                "VAULT", "earn", codes.castled.allium.economy.EconomyRequest.Kind.DEPOSIT, "VAULT", earned, null, new codes.castled.allium.economy.Money(5_000))));
        assertInstanceOf(codes.castled.allium.economy.EconomyResult.Committed.class, economy.execute(economy.request(UUID.randomUUID(),
                "VAULT", "spend", codes.castled.allium.economy.EconomyRequest.Kind.WITHDRAW, "VAULT", overspent, null, new codes.castled.allium.economy.Money(8_000))));

        Map<UUID, LegacyDestinationPlan.ExistingAccount> accounts = Map.of(
                untouched, new LegacyDestinationPlan.ExistingAccount(start, 0L, start, false),
                zero, new LegacyDestinationPlan.ExistingAccount(start, 0L, start, false),
                earned, new LegacyDestinationPlan.ExistingAccount(start + 5_000, 0L, start, false),
                overspent, new LegacyDestinationPlan.ExistingAccount(start - 8_000, 0L, start, false));
        Destination dest = new Destination(Map.of(), Map.of(), Map.of(), accounts, Set.of(), Set.of(), Map.of(),
                ledger.hashes(LegacyDestinationPlan.SOURCE), Map.of(named, "NewName"));
        var plan = LegacyDestinationPlan.build(snapshot, name -> Optional.empty(), dest, now, settings);
        assertEquals(4L, plan.counts(Domain.BALANCE).get(Status.IMPORT), "every starting balance is replaced");
        assertTrue(plan.records().stream().anyMatch(r -> r.domain() == Domain.BALANCE && r.owner().equals(earned)
                && r.reason().contains("+50.00")), "the report shows the change that is kept");
        assertEquals(2L, plan.counts(Domain.NAME).get(Status.IMPORT));
        assertEquals(1L, plan.counts(Domain.NAME).get(Status.BLOCKED), "a name with a space is not an account name");
        assertEquals(1L, plan.counts(Domain.NAME).get(Status.SKIPPED), "a name this server knows is kept");

        var targets = new LegacyDestinationApplier.Targets("srv-1", economy, travel, teleports, null, null, null, names);
        var applied = LegacyDestinationApplier.apply(plan, "legacy-20261128-231750", ledger, targets);
        assertEquals(6L, LegacyDestinationApplier.counts(applied).get(Result.APPLIED));
        java.util.function.Function<UUID, Long> balance = id -> assertInstanceOf(
                codes.castled.allium.economy.EconomyResult.Found.class, economy.balance(id)).book().minor();
        assertEquals(78_408_950L, balance.apply(untouched));
        assertEquals(0L, balance.apply(zero));
        assertEquals(20_000L, balance.apply(earned), "150 from legacy plus the 50 earned since");
        assertEquals(0L, balance.apply(overspent), "spent more of the starting balance than legacy held: empty, never negative");
        assertEquals(".Bedrock_One", names.byUuid(untouched).orElseThrow().name());
        assertEquals("NewName", names.byUuid(named).orElseThrow().name());

        var again = LegacyDestinationApplier.apply(plan, "legacy-20261128-231751", ledger, targets);
        assertEquals(0L, LegacyDestinationApplier.counts(again).get(Result.APPLIED));
        assertEquals(78_408_950L, balance.apply(untouched), "a second apply changes nothing");
        assertNull(codes.castled.allium.importer.OpeningBalances.replace(economy, ledger, "essentials", "import:essentials",
                "balance", untouched.toString(), "other", untouched, new codes.castled.allium.economy.Money(10_000), "essentials-run", null),
                "once an import set an account, another import does not replace it");
    }

    @Test
    void legacyPvpPreferencesImportAndRespectExistingOverrides(@TempDir Path dir) throws Exception {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        long now = 1_750_000_000_000L;

        LegacyAlliumSnapshot snapshot;
        try (Connection legacy = DriverManager.getConnection("jdbc:sqlite::memory:");
             java.sql.Statement st = legacy.createStatement()) {
            st.execute("CREATE TABLE player_data (uuid VARCHAR(36) PRIMARY KEY, name VARCHAR(32), pvp_enabled BOOLEAN)");
            st.execute("INSERT INTO player_data VALUES ('" + alice + "', 'Alice', FALSE)");
            st.execute("INSERT INTO player_data VALUES ('" + bob + "', 'Bob', TRUE)");
            snapshot = LegacyAlliumReader.read(legacy);
        }

        assertEquals(2, snapshot.pvpPreferences().size());

        ConnectionSource cs = () -> DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("allium-pvp.db"));
        var travel = new TravelRepository(cs, SqlDialect.SQLITE, () -> now);
        var teleports = new TeleportRepository(cs, SqlDialect.SQLITE, () -> now);
        var prefs = new codes.castled.allium.preference.PreferenceRepository(cs, SqlDialect.SQLITE, () -> now);
        var ledger = new ImportLedger(cs, SqlDialect.SQLITE, () -> now);
        travel.migrate();
        teleports.migrate();
        prefs.migrate();
        ledger.migrate();

        // Bob already explicitly set PvP to false in recode; legacy true must be flagged as CONFLICT and kept.
        prefs.apply(bob, codes.castled.allium.preference.PreferenceChange.set(
                codes.castled.allium.preference.PreferenceKey.PVP_ENABLED, false));

        Destination dest = new Destination(
                Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), Set.of(),
                Map.of(bob, Boolean.FALSE),
                ledger.hashes(LegacyDestinationPlan.SOURCE)
        );
        var plan = LegacyDestinationPlan.build(snapshot, name -> Optional.empty(), dest, now, null);
        assertEquals(1L, plan.counts(Domain.PVP).get(Status.IMPORT));
        assertEquals(1L, plan.counts(Domain.PVP).get(Status.CONFLICT));

        var targets = new LegacyDestinationApplier.Targets("srv-1", null, travel, teleports, null, null, prefs);
        var applied = LegacyDestinationApplier.apply(plan, "legacy-20261124-130000", ledger, targets);
        assertEquals(1L, LegacyDestinationApplier.counts(applied).get(Result.APPLIED));
        assertEquals(Boolean.FALSE, prefs.load(alice).orElseThrow().pvpEnabled());
        assertEquals(Boolean.FALSE, prefs.load(bob).orElseThrow().pvpEnabled());

        // Replaying the plan is idempotent.
        var replay = LegacyDestinationApplier.apply(plan, "legacy-20261124-130001", ledger, targets);
        assertEquals(1L, LegacyDestinationApplier.counts(replay).get(Result.REPLAYED));
    }

    static Destination destination(TravelRepository travel, TeleportRepository teleports, ImportLedger ledger) throws Exception {
        return new Destination(travel.allHomes(), travel.warps(), teleports.slot("logout"), ledger.hashes(LegacyDestinationPlan.SOURCE));
    }

    static Map<String, Record> byKey(LegacyDestinationPlan plan, Domain domain) {
        Map<String, Record> out = new java.util.LinkedHashMap<>();
        for (Record r : plan.records()) if (r.domain() == domain) out.putIfAbsent(r.key(), r);
        return out;
    }
}
