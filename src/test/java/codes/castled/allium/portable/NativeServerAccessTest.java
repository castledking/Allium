package codes.castled.allium.portable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Lockdown, maintenance and group ban/mute lengths on Fabric and NeoForge. */
class NativeServerAccessTest {
    @TempDir
    Path folder;

    private static NativeYaml yaml(String... lines) {
        return NativeYaml.parse(Arrays.asList(lines));
    }

    private static final NativeServerAccess.Permissions NONE = (permission, fallback) -> fallback;

    @Test
    void refusesWhoCannotBypassAndShowsTheReason() throws Exception {
        NativeServerAccess access = new NativeServerAccess(folder);
        NativeYaml config = yaml("moderation:", "  lockdown:", "    message: '&c[{reason}]'", "    allowed:", "      - Steve",
                "      - 00000000-0000-0000-0000-00000000000a");
        UUID alex = UUID.randomUUID();
        assertNull(access.refusal(config, alex, "Alex", false, NONE), "nothing is on");

        access.turnOn(NativeServerAccess.Mode.LOCKDOWN, null, "Admin", 5L);
        assertEquals(NativeServerAccess.Mode.LOCKDOWN, access.refusal(config, alex, "Alex", false, NONE));
        assertEquals("&c[Server is on lockdown. Please try again later.]", access.text(config, NativeServerAccess.Mode.LOCKDOWN));
        assertNull(access.refusal(config, alex, "Alex", true, NONE), "operators bypass by default");
        assertNull(access.refusal(config, UUID.randomUUID(), "steve", false, NONE), "allowed by name, any case");
        assertNull(access.refusal(config, UUID.fromString("00000000-0000-0000-0000-00000000000a"), "Other", false, NONE), "allowed by UUID");
        assertNull(access.refusal(config, alex, "Alex", false, (permission, fallback) -> permission.equals("allium.lockdown.bypass")),
                "a granted bypass lets a player in");
        assertNotNull(access.refusal(config, alex, "Alex", true, (permission, fallback) -> false), "a denied bypass keeps an operator out");

        access.turnOn(NativeServerAccess.Mode.LOCKDOWN, "Back at 5", "Admin", 6L);
        assertEquals("&c[Back at 5]", access.text(config, NativeServerAccess.Mode.LOCKDOWN));
    }

    @Test
    void maintenanceWinsAndBothLastAcrossRestarts() throws Exception {
        NativeServerAccess access = new NativeServerAccess(folder);
        NativeYaml config = yaml("moderation:", "  maintenance:", "    kick-online: false");
        access.turnOn(NativeServerAccess.Mode.LOCKDOWN, "it's closed", "Admin", 10L);
        access.turnOn(NativeServerAccess.Mode.MAINTENANCE, null, "Console", 20L);
        assertEquals(NativeServerAccess.Mode.MAINTENANCE, access.refusal(config, UUID.randomUUID(), "Alex", false, NONE));
        assertFalse(NativeServerAccess.Settings.read(config, NativeServerAccess.Mode.MAINTENANCE).kickOnline);
        assertTrue(NativeServerAccess.Settings.read(yaml(), NativeServerAccess.Mode.MAINTENANCE).kickOnline, "maintenance kicks by default");
        assertFalse(NativeServerAccess.Settings.read(yaml(), NativeServerAccess.Mode.LOCKDOWN).kickOnline);

        NativeServerAccess restarted = new NativeServerAccess(folder);
        assertEquals("it's closed", restarted.active(NativeServerAccess.Mode.LOCKDOWN).reason);
        assertEquals("Admin", restarted.active(NativeServerAccess.Mode.LOCKDOWN).by);
        assertEquals(10L, restarted.active(NativeServerAccess.Mode.LOCKDOWN).since);
        assertNull(restarted.active(NativeServerAccess.Mode.MAINTENANCE).reason, "no reason means the default");

        assertTrue(restarted.turnOff(NativeServerAccess.Mode.MAINTENANCE));
        assertFalse(restarted.turnOff(NativeServerAccess.Mode.MAINTENANCE));
        assertEquals(NativeServerAccess.Mode.LOCKDOWN, new NativeServerAccess(folder).refusal(config, UUID.randomUUID(), "Alex", false, NONE));
        assertTrue(restarted.stateText().contains("reason: 'it''s closed'"), restarted.stateText());
    }

    @Test
    void readsTheBukkitPluginsStateFile() throws Exception {
        Files.write(folder.resolve(NativeServerAccess.STATE_FILE), Arrays.asList(
                "maintenance:", "  enabled: true", "  reason: Updating", "  by: Admin", "  since: 42",
                "lockdown:", "  enabled: false"), StandardCharsets.UTF_8);
        NativeServerAccess access = new NativeServerAccess(folder);
        assertEquals("Updating", access.active(NativeServerAccess.Mode.MAINTENANCE).reason);
        assertNull(access.active(NativeServerAccess.Mode.LOCKDOWN));
        assertNull(access.problem());
    }

    @Test
    void groupLengthsUseTheLongestGroupAndKeepShorterRequests() {
        List<String> warnings = new ArrayList<>();
        NativeGroupLengths lengths = NativeGroupLengths.read(yaml("moderation:", "  group-lengths:",
                "    mod:", "      mute: 1d", "      ban: 7d",
                "    admin:", "      mute: 7d", "      ban: 30d",
                "    helper:", "      mute: soon", "      kick: 1h"), warnings);
        assertEquals(2, warnings.size(), warnings.toString());
        long day = 86_400_000L;

        NativeGroupLengths.Decision permanent = lengths.apply(group -> group.equals("mod"), NativeGroupLengths.Action.BAN, 0L);
        assertTrue(permanent.limited());
        assertEquals(7 * day, permanent.millis);
        assertEquals("mod", permanent.group);

        NativeGroupLengths.Decision both = lengths.apply(group -> true, NativeGroupLengths.Action.MUTE, 30 * day);
        assertEquals(7 * day, both.millis, "the longer of two groups applies");
        assertEquals("admin", both.group);

        NativeGroupLengths.Decision shorter = lengths.apply(group -> group.equals("mod"), NativeGroupLengths.Action.MUTE, 3_600_000L);
        assertFalse(shorter.limited());
        assertEquals(3_600_000L, shorter.millis);

        NativeGroupLengths.Decision outside = lengths.apply(group -> false, NativeGroupLengths.Action.BAN, 0L);
        assertFalse(outside.limited());
        assertEquals(0L, outside.millis, "staff in no group may ban for ever");

        assertTrue(NativeGroupLengths.read(yaml("moderation:", "  group-lengths: {}"), null).isEmpty());
    }
}
