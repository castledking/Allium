package codes.castled.allium.command;

import org.bukkit.command.Command;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** force-register-core-command: /core is taken from another plugin, which keeps its own labels. */
class CoreLabelClaimTest {
    @Test
    void theLabelIsTakenFromAnotherPluginWhoseOtherFormsStay() {
        Command allium = mock(Command.class);
        PluginCommand coreProtect = mock(PluginCommand.class);
        Map<String, Command> known = new HashMap<>();
        known.put("core", coreProtect);
        known.put("co", coreProtect);
        known.put("coreprotect", coreProtect);
        known.put("coreprotect:core", coreProtect);

        CommandMapBridge.AliasClaim claim = CommandMapBridge.forceServerAlias(known, allium, "Core");
        assertTrue(claim.reachable());
        assertTrue(claim.changed());
        assertSame(coreProtect, claim.previous());
        assertSame(allium, known.get("core"));
        assertSame(coreProtect, known.get("co"));
        assertSame(coreProtect, known.get("coreprotect"));
        assertSame(coreProtect, known.get("coreprotect:core"));

        CommandMapBridge.AliasClaim again = CommandMapBridge.forceServerAlias(known, allium, "core");
        assertFalse(again.changed(), "already ours: nothing to resync");
    }

    @Test
    void aFreeLabelIsClaimedToo() {
        Command allium = mock(Command.class);
        Map<String, Command> known = new HashMap<>();
        CommandMapBridge.AliasClaim claim = CommandMapBridge.forceServerAlias(known, allium, "core");
        assertTrue(claim.changed());
        assertNull(claim.previous());
        assertSame(allium, known.get("core"));
    }

    @Test
    void theLogNamesThePluginAndTheLabelsItKeeps() {
        PluginCommand coreProtect = mock(PluginCommand.class);
        Plugin owner = mock(Plugin.class);
        when(owner.getName()).thenReturn("CoreProtect");
        when(coreProtect.getPlugin()).thenReturn(owner);
        when(coreProtect.getName()).thenReturn("coreprotect");
        when(coreProtect.getAliases()).thenReturn(List.of("core", "co"));
        assertEquals("CoreProtect's is still /coreprotect:core, /coreprotect, /co", CoreLabelClaim.describe(coreProtect));

        // CoreProtect 24 declares core as a command of its own.
        PluginCommand ownCore = mock(PluginCommand.class);
        when(ownCore.getPlugin()).thenReturn(owner);
        when(ownCore.getName()).thenReturn("core");
        when(ownCore.getAliases()).thenReturn(List.of());
        assertEquals("CoreProtect's is still /coreprotect:core", CoreLabelClaim.describe(ownCore));
    }

    @Test
    void legacyRuntimeClaimsTheSameWay() throws Exception {
        Command allium = mock(Command.class);
        Command coreProtect = mock(Command.class);
        Map<String, Command> known = new HashMap<>();
        known.put("core", coreProtect);
        Class<?> manager = Class.forName("codes.castled.allium.legacy.LegacyCommandManager");
        var force = manager.getDeclaredMethod("forceLabel", Map.class, org.bukkit.Server.class, Command.class, String.class);
        force.setAccessible(true);
        assertSame(coreProtect, force.invoke(null, known, null, allium, "core"));
        assertSame(allium, known.get("core"));
        assertSame(allium, force.invoke(null, known, null, allium, "core"), "unchanged the second time");
    }

    @Test
    void godLabelIsTakenFromAnotherPluginAndDescribedProperly() {
        Command alliumGod = mock(Command.class);
        PluginCommand wgGod = mock(PluginCommand.class);
        Plugin worldGuard = mock(Plugin.class);
        when(worldGuard.getName()).thenReturn("WorldGuard");
        when(wgGod.getPlugin()).thenReturn(worldGuard);
        when(wgGod.getName()).thenReturn("god");
        when(wgGod.getAliases()).thenReturn(List.of());

        Map<String, Command> known = new HashMap<>();
        known.put("god", wgGod);
        known.put("worldguard:god", wgGod);

        CommandMapBridge.AliasClaim claim = CommandMapBridge.forceServerAlias(known, alliumGod, "god");
        assertTrue(claim.reachable());
        assertTrue(claim.changed());
        assertSame(wgGod, claim.previous());
        assertSame(alliumGod, known.get("god"));
        assertSame(wgGod, known.get("worldguard:god"));
        assertEquals("WorldGuard's is still /worldguard:god", CoreLabelClaim.describe(wgGod, "god"));
    }

    @Test
    void healLabelIsTakenFromWorldGuardAndDescribedProperly() {
        Command alliumHeal = mock(Command.class);
        PluginCommand wgHeal = mock(PluginCommand.class);
        Plugin worldGuard = mock(Plugin.class);
        when(worldGuard.getName()).thenReturn("WorldGuard");
        when(wgHeal.getPlugin()).thenReturn(worldGuard);
        when(wgHeal.getName()).thenReturn("heal");
        when(wgHeal.getAliases()).thenReturn(List.of());

        Map<String, Command> known = new HashMap<>();
        known.put("heal", wgHeal);
        known.put("worldguard:heal", wgHeal);

        CommandMapBridge.AliasClaim claim = CommandMapBridge.forceServerAlias(known, alliumHeal, "heal");
        assertTrue(claim.reachable());
        assertTrue(claim.changed());
        assertSame(wgHeal, claim.previous());
        assertSame(alliumHeal, known.get("heal"));
        assertSame(wgHeal, known.get("worldguard:heal"));
        assertEquals("WorldGuard's is still /worldguard:heal", CoreLabelClaim.describe(wgHeal, "heal"));
    }
}
