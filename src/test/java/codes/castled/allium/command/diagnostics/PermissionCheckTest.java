package codes.castled.allium.command.diagnostics;

import codes.castled.allium.message.Messages;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** /checkperm: the answer and where it comes from. */
class PermissionCheckTest {

    private static Plugin plugin(String name, Permission... declared) {
        Plugin plugin = mock(Plugin.class);
        when(plugin.getName()).thenReturn(name);
        when(plugin.isEnabled()).thenReturn(true);
        PluginDescriptionFile description = mock(PluginDescriptionFile.class);
        when(description.getPermissions()).thenReturn(List.of(declared));
        when(plugin.getDescription()).thenReturn(description);
        return plugin;
    }

    private static PermissionAttachmentInfo info(Player player, String permission, boolean value, Plugin by) {
        PermissionAttachment attachment = by == null ? null : new PermissionAttachment(by, player);
        return new PermissionAttachmentInfo(player, permission, attachment, value);
    }

    private static Player player(String name, boolean op, Set<PermissionAttachmentInfo> effective, Map<String, Boolean> set) {
        Player player = mock(Player.class);
        when(player.getName()).thenReturn(name);
        when(player.isOp()).thenReturn(op);
        when(player.getEffectivePermissions()).thenReturn(effective);
        when(player.isPermissionSet(anyString())).thenAnswer(call -> set.containsKey(call.<String>getArgument(0)));
        when(player.hasPermission(anyString())).thenAnswer(call -> set.getOrDefault(call.<String>getArgument(0), false));
        return player;
    }

    @Test
    void anAttachmentNamesItsPluginAndTheDeclarationAndParentsFollow() {
        Permission fly = new Permission("allium.fly", PermissionDefault.OP);
        Permission all = new Permission("allium.*", PermissionDefault.OP, Map.of("allium.fly", true));
        Plugin allium = plugin("Allium", fly, all), other = plugin("PermsLite");
        PluginManager plugins = mock(PluginManager.class);
        when(plugins.getPermission("allium.fly")).thenReturn(fly);
        when(plugins.getPermissions()).thenReturn(Set.of(fly, all));
        when(plugins.getPlugins()).thenReturn(new Plugin[]{allium, other});
        Player steve = mock(Player.class);
        Set<PermissionAttachmentInfo> effective = Set.of(info(steve, "allium.fly", true, other), info(steve, "group.builder", true, null));
        Player player = player("Steve", false, effective, Map.of("allium.fly", true, "allium.*", true, "group.builder", true));

        var facts = PermissionCheck.facts(player, "Allium.Fly", plugins);
        assertEquals(PermissionCheck.Source.ATTACHMENT, facts.source());
        assertEquals(List.of(
                new Line(Messages.CHECK_PERM_HAS, "{player}", "Steve", "{permission}", "allium.fly"),
                new Line(Messages.CHECK_PERM_ATTACHMENT, "{plugin}", "PermsLite"),
                new Line(Messages.CHECK_PERM_DECLARED, "{plugins}", "Allium", "{default}", "op"),
                new Line(Messages.CHECK_PERM_PARENTS, "{parents}", "allium.*"),
                new Line(Messages.CHECK_PERM_GROUPS, "{groups}", "builder")), PermissionCheck.lines(facts));
    }

    @Test
    void withLuckPermsASetValueIsLuckPermsToExplain() {
        PluginManager plugins = mock(PluginManager.class);
        when(plugins.getPlugins()).thenReturn(new Plugin[0]);
        when(plugins.getPermissions()).thenReturn(Set.of());
        when(plugins.isPluginEnabled("LuckPerms")).thenReturn(true);
        Player player = player("Alex", false, Set.of(), Map.of("essentials.fly", false));
        var lines = PermissionCheck.lines(PermissionCheck.facts(player, "essentials.fly", plugins));
        assertEquals(new Line(Messages.CHECK_PERM_LACKS, "{player}", "Alex", "{permission}", "essentials.fly"), lines.get(0));
        assertEquals(new Line(Messages.CHECK_PERM_LUCKPERMS, "{player}", "Alex", "{permission}", "essentials.fly"), lines.get(1));
        assertEquals(2, lines.size(), "no declaration, parents or groups to show");
    }

    @Test
    void otherwiseTheDefaultOrNothingDecides() {
        Permission notOp = new Permission("allium.spawn", PermissionDefault.TRUE);
        PluginManager plugins = mock(PluginManager.class);
        when(plugins.getPlugins()).thenReturn(new Plugin[0]);
        when(plugins.getPermissions()).thenReturn(Set.of(notOp));
        when(plugins.getPermission("allium.spawn")).thenReturn(notOp);
        Player op = player("Opal", true, Set.of(), Map.of("allium.spawn", true, "made.up", true));

        var lines = PermissionCheck.lines(PermissionCheck.facts(op, "allium.spawn", plugins));
        assertEquals(new Line(Messages.CHECK_PERM_DEFAULT_OP, "{default}", "true", "{player}", "Opal"), lines.get(1));
        assertEquals(new Line(Messages.CHECK_PERM_REGISTERED, "{default}", "true"), lines.get(2), "registered without a plugin.yml entry");

        lines = PermissionCheck.lines(PermissionCheck.facts(op, "made.up", plugins));
        assertEquals(List.of(new Line(Messages.CHECK_PERM_HAS, "{player}", "Opal", "{permission}", "made.up"),
                new Line(Messages.CHECK_PERM_UNREGISTERED)), lines);
        assertEquals("not op", PermissionCheck.defaultName(PermissionDefault.NOT_OP));
    }
}
