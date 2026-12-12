package codes.castled.allium.voting;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Sites and cooldowns, the store's counting, reward parsing and the delayed broadcast. */
class VoteCoreTest {
    private static final ZoneId UTC = ZoneId.of("UTC");

    @TempDir
    Path folder;

    private final List<String> warnings = new ArrayList<>();

    private static long at(String isoUtc) {
        return ZonedDateTime.parse(isoUtc + "Z[UTC]").toInstant().toEpochMilli();
    }

    @Test
    void rollingCooldownsCountFromTheLastVoteAndDailyOnesFromTheReset() {
        VoteSite rolling = new VoteSite("a", "A", List.of("A"), "", true, true, Duration.ofHours(24), 0, 0, UTC, null);
        long vote = at("2026-12-10T18:00:00");
        assertEquals(vote + Duration.ofHours(24).toMillis(), rolling.nextEligible(vote, at("2026-12-11T09:00:00")));
        assertTrue(rolling.available(vote, at("2026-12-11T18:00:00")));

        VoteSite daily = new VoteSite("b", "B", List.of("B"), "", true, false, null, 0, 0, UTC, null);
        assertEquals(at("2026-12-11T00:00:00"), daily.nextEligible(vote, at("2026-12-10T23:00:00")));
        assertTrue(daily.available(vote, at("2026-12-11T00:00:01")), "a new day after the reset");
        assertEquals(0, daily.nextEligible(0, at("2026-12-10T23:00:00")), "never voted");
    }

    @Test
    void sitesMapEveryServiceNameAndWarnAboutClashes() {
        Map<String, Object> listed = new java.util.LinkedHashMap<>();
        listed.put("pmc", Map.of("name", "Planet Minecraft", "services", List.of("PlanetMinecraft.com", "PMC")));
        listed.put("other", Map.of("services", List.of("pmc")));
        VoteSites sites = VoteSites.read(new VoteSettings(Map.of("sites", listed)), warnings::add);
        assertEquals("pmc", sites.byService("planetminecraft.COM").id());
        assertEquals("pmc", sites.byService("PMC").id());
        assertFalse(sites.accepts("Unknown List"));
        assertEquals(1, warnings.size(), warnings.toString());
    }

    @Test
    void theStoreCountsStreaksPeriodsAndRepeats() throws Exception {
        VoteStore store = new VoteStore(folder, UTC, warnings::add);
        UUID steve = UUID.randomUUID();
        VoteStore.Counted first = store.count(steve, "Steve", "pmc", at("2026-12-10T10:00:00"), "PMC", "1.2.3.4");
        assertTrue(first.firstToday() && first.streakGrew());
        assertEquals(1, first.after().streak);
        assertTrue(store.count(steve, "Steve", "pmc", at("2026-12-10T10:00:30"), "PMC", "").duplicate(), "a list retrying");
        VoteStore.Counted second = store.count(steve, "Steve", "mcsl", at("2026-12-10T11:00:00"), "MCSL", "");
        assertFalse(second.firstToday());
        assertEquals(2, second.after().total);
        VoteStore.Counted nextDay = store.count(steve, "Steve", "pmc", at("2026-12-11T10:00:00"), "PMC", "");
        assertEquals(2, nextDay.after().streak);
        assertEquals(1, nextDay.after().day, "the day counter rolled over");
        VoteStore.PlayerRecord later = store.get(steve, "Steve", at("2026-12-14T10:00:00"));
        assertEquals(0, later.streak, "a missed day ends the streak");
        assertEquals(2, later.bestStreak);
        assertEquals(List.of("Steve"), store.top(VoteStore.Period.MONTH, 10, at("2026-12-11T12:00:00")).stream().map(r -> r.name).toList());
        assertTrue(store.top(VoteStore.Period.MONTH, 10, at("2027-01-02T12:00:00")).isEmpty(), "a new month");
        store.close();

        VoteStore reread = new VoteStore(folder, UTC, warnings::add);
        assertEquals(3, reread.get(steve, null, at("2026-12-11T12:00:00")).total);
        assertTrue(Files.readString(folder.resolve("votes.log"), StandardCharsets.UTF_8).contains("\tPMC\tSteve\t1.2.3.4"));
        reread.close();
    }

    @Test
    void votesBeforeTheFirstJoinMoveToTheUuidWithTheirRewards() throws Exception {
        VoteStore store = new VoteStore(folder, UTC, warnings::add);
        store.count(null, "Alex", "pmc", at("2026-12-10T10:00:00"), "PMC", "");
        store.queue(null, "Alex", new VoteStore.Pending("MESSAGE", "hi", 1));
        UUID alex = UUID.randomUUID();
        store.joined(alex, "Alex");
        assertEquals(1, store.get(alex, null, at("2026-12-10T12:00:00")).total);
        assertEquals(1, store.takePending(alex, "Alex").size());
        assertTrue(store.takePending(alex, "Alex").isEmpty());
        store.close();
    }

    @Test
    void rewardsReadTaggedActionsTheOldKeysAndLuckyChances() {
        VoteRewards rewards = VoteRewards.read(new VoteSettings(Map.of(
                "every-site-reward", Map.of("commands", List.of("/eco give %player% 5"), "messages", List.of("Thanks"),
                        "broadcast", "%player% voted", "sound", "entity.player.levelup",
                        "lucky", Map.of("1", Map.of("actions", List.of("[console] give %player% diamond")))),
                "milestones", Map.of("2", Map.of("actions", List.of("[broadcast] two"))),
                "sites", Map.of("pmc", Map.of("actions", List.of("[player] spawn", "[nope] x"))))), warnings::add);
        assertEquals(1, warnings.size(), "the unknown tag");
        VoteStore.PlayerRecord record = new VoteStore.PlayerRecord();
        record.total = 2;
        List<VoteRewards.Action> earned = rewards.earned("pmc", new VoteStore.Counted(record, false, false, false), false, new Random(1));
        assertEquals(List.of(
                new VoteRewards.Action(VoteRewards.Kind.CONSOLE, "eco give %player% 5"),
                new VoteRewards.Action(VoteRewards.Kind.MESSAGE, "Thanks"),
                new VoteRewards.Action(VoteRewards.Kind.BROADCAST, "%player% voted"),
                new VoteRewards.Action(VoteRewards.Kind.SOUND, "entity.player.levelup"),
                new VoteRewards.Action(VoteRewards.Kind.CONSOLE, "give %player% diamond"),
                new VoteRewards.Action(VoteRewards.Kind.PLAYER, "spawn"),
                new VoteRewards.Action(VoteRewards.Kind.BROADCAST, "two")), earned);
        assertEquals(new VoteRewards.Action(VoteRewards.Kind.CONSOLE, "say hi"), VoteRewards.parse("say hi"));
    }

    @Test
    void theDelayedBroadcastSendsOneLinePerVoter() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        List<String> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        DelayedBroadcast delayed = new DelayedBroadcast(new DelayedBroadcast.Settings(true, 1,
                "%player% voted %votecount% %times% (%votes%)", "time", "times"), timer, sent::add);
        delayed.voted("Steve");
        delayed.voted("steve");
        delayed.voted("Steve");
        delayed.voted("Alex");
        assertTrue(sent.isEmpty());
        Thread.sleep(1500);
        assertEquals(List.of("Steve voted 3 times (3)", "Alex voted 1 time (1)"), sent);
        delayed.voted("Steve");
        delayed.flush();
        assertEquals("Steve voted 1 time (1)", sent.get(2));
        timer.shutdownNow();
        assertTrue(timer.awaitTermination(1, TimeUnit.SECONDS));
    }

    @Test
    void theDefaultTokenIsWrittenIntoConfigYmlKeepingComments() throws Exception {
        Path config = folder.resolve("config.yml");
        Files.writeString(config, "votifier:\n  # keep me\n  tokens:\n    default: ''\n  debug: false\nmessages:\n  default: ''\n");
        assertTrue(VoteService.fillDefaultToken(config, "abc123"));
        assertEquals("votifier:\n  # keep me\n  tokens:\n    default: 'abc123'\n  debug: false\nmessages:\n  default: ''\n",
                Files.readString(config));
        assertFalse(VoteService.fillDefaultToken(config, "again"), "already filled");
    }

    @Test
    void placeholdersFillFromTheRecord() {
        VoteStore.PlayerRecord record = new VoteStore.PlayerRecord();
        record.total = 7;
        record.streak = 3;
        VoteSite site = new VoteSite("pmc", "Planet Minecraft", List.of("PMC"), "", true, true, null, 0, 0, UTC, null);
        assertEquals("Steve 7 3 Planet Minecraft PMC", VoteService.fill("%player% %total% %streak% %site% %service%", "Steve", site, "PMC", record));
        assertEquals("3h 05m", VoteService.duration(Duration.ofMinutes(185).toMillis()));
        assertEquals("4m 09s", VoteService.duration(249_000));
    }

    @Test
    void oldConfigsAndOnlyMissingFilesAreImported() throws Exception {
        Path old = folder.resolve("voting");
        Path destination = folder.resolve("addons/Voting");
        Files.createDirectories(old.resolve("keys"));
        Files.createDirectories(destination);
        Files.writeString(old.resolve("config.yml"), "enabled: false");
        Files.writeString(old.resolve("sites.yml"), "sites: {}");
        Files.writeString(old.resolve("keys/public.key"), "original");
        Files.writeString(destination.resolve("sites.yml"), "custom");
        VoteService.importLegacyFiles(destination);
        assertEquals("custom", Files.readString(destination.resolve("sites.yml")));
        assertEquals("original", Files.readString(destination.resolve("keys/public.key")));
        assertEquals("enabled: false", Files.readString(destination.resolve("config.yml")));
        assertTrue(Files.isRegularFile(old.resolve("config.yml")));

        var config = VoteService.Config.read(new VoteSettings(Map.of("listener-enabled", false, "disable-v1-protocol", true,
                "port", 8200, "tokens", Map.of("list.tld", "token"),
                "DelayedBroadcast", Map.of("Enabled", true, "DelaySeconds", 19, "Message", "%player% %votes%"))), warnings::add);
        assertFalse(config.votifier());
        assertFalse(config.protocolV1());
        assertEquals(8200, config.port());
        assertEquals("token", config.tokens().get("list.tld"));
        assertEquals(19, config.delayed().delaySeconds());
        assertEquals("%player% %votes%", config.delayed().message());
        var sites = VoteSites.read(new VoteSettings(Map.of("sites", Map.of("old", Map.of(
                "display-name", "My List", "service", "PMC", "vote-url", "https://example.org/",
                "cooldown", Map.of("type", "FIXED_DAILY", "timezone", "UTC")),
                "retired", Map.of("enabled", false)))), warnings::add);
        assertFalse(sites.byService("PMC").rolling());
        assertEquals("My List", sites.byId("old").name());
        assertTrue(VoteCommands.validUrl(sites.byId("old").url()));
        assertFalse(VoteCommands.validUrl("javascript:alert(1)"));
        assertFalse(sites.accepts("retired"));
    }

    @Test
    void retryAfterRestartIsIgnoredAndAReusedNameCannotClaimSomeoneElsesReward() throws Exception {
        UUID first = UUID.randomUUID();
        long now = System.currentTimeMillis();
        VoteStore store = new VoteStore(folder, UTC, warnings::add);
        store.count(first, "Alex", "pmc", now, "PMC", "");
        store.queue(first, "Alex", new VoteStore.Pending("MESSAGE", "earned", now));
        store.close();
        VoteStore next = new VoteStore(folder, UTC, warnings::add);
        assertTrue(next.count(first, "Alex", "pmc", now + 5000, "PMC", "").duplicate());
        assertTrue(next.takePending(UUID.randomUUID(), "Alex").isEmpty());
        assertEquals(1, next.takePending(first, "Alex").size());
        next.close();
    }
}
