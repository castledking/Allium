package codes.castled.allium.hide;

import codes.castled.allium.PluginStart;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * /help and the command list resolve every command for one player: a batch reads the player's
 * permissions once and the registry once, however many commands it checks, and decides as before.
 */
class HideResolverBatchTest {
    /** A plugin command without a plugin.yml permission, which sends the resolver to the registry. */
    static class Plain extends Command implements PluginIdentifiableCommand {
        final Plugin owner;

        Plain(String name, Plugin owner) {
            super(name);
            this.owner = owner;
        }

        @Override public boolean execute(CommandSender sender, String label, String[] args) { return true; }

        @Override public Plugin getPlugin() { return owner; }
    }

    @Test
    void aBatchReadsThePlayersPermissionsAndTheRegistryOnce() {
        PluginStart plugin = mock(PluginStart.class);
        Server server = mock(Server.class);
        PluginManager manager = mock(PluginManager.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(manager);
        Set<Permission> registered = new HashSet<>();
        for (int i = 0; i < 40; i++) registered.add(new Permission("shop" + i + ".command.cmd" + i));
        registered.add(new Permission("other.unrelated"));
        when(manager.getPermissions()).thenReturn(registered);
        Player player = mock(Player.class);
        Set<PermissionAttachmentInfo> effective = new HashSet<>();
        effective.add(new PermissionAttachmentInfo(player, "shop3.command.cmd3", null, true));
        when(player.getEffectivePermissions()).thenReturn(effective);
        when(player.hasPermission("shop3.command.cmd3")).thenReturn(true);

        Map<String, Command> commands = new HashMap<>();
        for (int i = 0; i < 40; i++) {
            Plugin owner = mock(Plugin.class);
            when(owner.getName()).thenReturn("Shop" + i);
            commands.put("cmd" + i, new Plain("cmd" + i, owner));
        }
        HidePermissionResolver resolver = new HidePermissionResolver(plugin);
        HidePermissionResolver.Batch batch = resolver.batch(player);
        Map<String, HidePermissionResolver.Decision> decisions = new HashMap<>();
        for (String label : commands.keySet()) decisions.put(label, resolver.resolve(batch, label, commands, Map.of()));

        verify(player, times(1)).getEffectivePermissions();
        verify(manager, times(1)).getPermissions();
        assertTrue(decisions.get("cmd3").allowed());
        assertEquals("shop3.command.cmd3", decisions.get("cmd3").permission());
        assertFalse(decisions.get("cmd4").allowed(), "a registered node the player lacks denies");
        assertEquals(HidePermissionResolver.Source.REGISTERED, decisions.get("cmd4").source());

        // The single-shot form decides the same.
        assertEquals(decisions.get("cmd4"), resolver.resolve(player, "cmd4", commands, Map.of()));
    }

    @Test
    void candidatesFromTheOwnersKeysMatchThoseFromTheWholeRegistry() {
        Plugin owner = mock(Plugin.class);
        when(owner.getName()).thenReturn("Nights");
        Command command = new Plain("shop", owner) {
            @Override public List<String> getAliases() { return List.of("store"); }
        };
        Set<String> registered = Set.of("nights.shop.command.open", "nights.shop.command.buy", "nights.*", "other.shop.command.open");
        List<String> whole = HidePermissionResolver.candidates("nights", command, "store", List.of(), registered);
        List<String> owners = HidePermissionResolver.candidates("nights", command, "store", List.of(),
                (java.util.Collection<String>) List.of("nights.shop.command.open", "nights.shop.command.buy"));
        assertEquals(whole, owners);
        assertEquals("nights.shop.command.open", whole.get(0));
    }
}
