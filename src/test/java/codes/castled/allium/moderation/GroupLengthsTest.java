package codes.castled.allium.moderation;

import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** moderation.group-lengths: the ban and mute lengths staff get from their LuckPerms groups. */
class GroupLengthsTest {

    private static final long HOUR = 3_600_000L, DAY = 24 * HOUR;

    private final List<String> warnings = new ArrayList<>();

    private GroupLengths read(String yaml) throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(yaml);
        return GroupLengths.read(config.getConfigurationSection("moderation"), warnings::add);
    }

    private static Player staff(Set<String> groups, boolean unlimited) {
        Player player = mock(Player.class);
        when(player.isPermissionSet(anyString())).thenAnswer(inv -> groups.contains(inv.<String>getArgument(0)));
        when(player.hasPermission(anyString())).thenAnswer(inv -> {
            String node = inv.getArgument(0);
            // An op: every permission not set explicitly is true, as Bukkit does for unregistered nodes.
            return groups.contains(node) || node.startsWith("group.") || node.endsWith(".unlimited") && unlimited;
        });
        return player;
    }

    @Test
    void theShippedLengthsAreModAndAdmin() throws Exception {
        YamlConfiguration shipped = new YamlConfiguration();
        try (var in = Objects.requireNonNull(getClass().getClassLoader().getResourceAsStream("modules/moderation.yml"))) {
            shipped.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        GroupLengths lengths = GroupLengths.read(shipped.getConfigurationSection("moderation"), warnings::add);
        assertTrue(warnings.isEmpty(), String.join(" | ", warnings));
        assertEquals(new GroupLengths.Decision(DAY, true, "mod"), lengths.apply(Set.of("mod")::contains, GroupLengths.Action.MUTE, null));
        assertEquals(new GroupLengths.Decision(7 * DAY, true, "mod"), lengths.apply(Set.of("mod")::contains, GroupLengths.Action.BAN, null));
        assertEquals(new GroupLengths.Decision(7 * DAY, true, "admin"), lengths.apply(Set.of("admin")::contains, GroupLengths.Action.MUTE, null));
        assertEquals(new GroupLengths.Decision(30 * DAY, true, "admin"), lengths.apply(Set.of("admin")::contains, GroupLengths.Action.BAN, null));
    }

    @Test
    void noTimeOrALongerOneGetsTheGroupsLengthAndAShorterOneStays() throws Exception {
        GroupLengths lengths = read("moderation:\n  group-lengths:\n    mod:\n      mute: 1d\n      ban: 7d\n");
        var mod = Set.of("mod");
        assertEquals(new GroupLengths.Decision(DAY, true, "mod"), lengths.apply(mod::contains, GroupLengths.Action.MUTE, null), "no time is permanent, so the group's length");
        assertEquals(new GroupLengths.Decision(DAY, true, "mod"), lengths.apply(mod::contains, GroupLengths.Action.MUTE, 3 * DAY));
        assertEquals(new GroupLengths.Decision(2 * HOUR, false, null), lengths.apply(mod::contains, GroupLengths.Action.MUTE, 2 * HOUR));
        assertEquals(new GroupLengths.Decision(DAY, false, null), lengths.apply(mod::contains, GroupLengths.Action.MUTE, DAY), "exactly the limit is not shortened");
        assertEquals(new GroupLengths.Decision(null, false, null), lengths.apply(Set.of("helper")::contains, GroupLengths.Action.BAN, null), "staff in no listed group are not limited");
    }

    @Test
    void theLongestOfSeveralGroupsAppliesPerAction() throws Exception {
        GroupLengths lengths = read("""
                moderation:
                  group-lengths:
                    Mod:
                      mute: 1d
                      ban: 7d
                    admin:
                      mute: 12h
                    helper:
                      mute: 1h
                """);
        var both = Set.of("mod", "admin", "helper");
        assertEquals(new GroupLengths.Decision(DAY, true, "mod"), lengths.apply(both::contains, GroupLengths.Action.MUTE, null));
        assertEquals(new GroupLengths.Decision(7 * DAY, true, "mod"), lengths.apply(both::contains, GroupLengths.Action.BAN, 30 * DAY));
        assertEquals(new GroupLengths.Decision(null, false, null), lengths.apply(Set.of("admin")::contains, GroupLengths.Action.BAN, null), "admin sets no ban length");
        assertEquals(new GroupLengths.Decision(HOUR, true, "helper"), lengths.apply(Set.of("helper")::contains, GroupLengths.Action.MUTE, null));
    }

    @Test
    void groupsComeFromLuckPermsNodesAndTheUnlimitedPermissionsLiftTheLimit() throws Exception {
        GroupLengths lengths = read("moderation:\n  group-lengths:\n    mod:\n      mute: 1d\n      ban: 7d\n");
        assertEquals(new GroupLengths.Decision(7 * DAY, true, "mod"), lengths.apply(staff(Set.of("group.mod"), false), GroupLengths.Action.BAN, null));
        assertEquals(new GroupLengths.Decision(null, false, null), lengths.apply(staff(Set.of(), false), GroupLengths.Action.BAN, null),
                "an op is not in group.mod just because unset nodes are true for ops");
        assertEquals(new GroupLengths.Decision(null, false, null), lengths.apply(staff(Set.of("group.mod"), true), GroupLengths.Action.BAN, null),
                "allium.ban.unlimited lifts it");
        assertEquals(new GroupLengths.Decision(null, false, null), lengths.apply(mock(CommandSender.class), GroupLengths.Action.MUTE, null), "the console is not limited");
        assertEquals("allium.mute.unlimited", GroupLengths.Action.MUTE.unlimitedPermission());
        assertEquals("allium.ban.unlimited", GroupLengths.Action.BAN.unlimitedPermission());
    }

    @Test
    void badValuesAreReportedAndLeftOut() throws Exception {
        GroupLengths lengths = read("""
                moderation:
                  group-lengths:
                    mod:
                      mute: soon
                      ban: 7d
                      kick: 1d
                    admin: 30d
                    helper:
                      ban: ''
                """);
        assertEquals(3, warnings.size(), String.join(" | ", warnings));
        assertTrue(warnings.get(0).contains("moderation.group-lengths.mod.mute") && warnings.get(0).contains("'soon'"), warnings.get(0));
        assertTrue(warnings.get(1).contains("mod.kick is not used"), warnings.get(1));
        assertTrue(warnings.get(2).contains("moderation.group-lengths.admin must be a section"), warnings.get(2));
        assertEquals(new GroupLengths.Decision(null, false, null), lengths.apply(Set.of("mod")::contains, GroupLengths.Action.MUTE, null));
        assertEquals(new GroupLengths.Decision(7 * DAY, true, "mod"), lengths.apply(Set.of("mod")::contains, GroupLengths.Action.BAN, null));
        assertTrue(read("moderation:\n  group-lengths: {}\n").isEmpty());
        assertTrue(read("other: 1\n").isEmpty());
    }
}
