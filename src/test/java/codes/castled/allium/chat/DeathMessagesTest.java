package codes.castled.allium.chat;

import codes.castled.allium.bukkit.chat.DeathMessages;
import codes.castled.allium.condition.ConditionContext;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class DeathMessagesTest {
    private final Player player = mock(Player.class);
    private final ConditionContext facts = mock(ConditionContext.class);
    private final List<String> warnings = new ArrayList<>();
    private final DeathMessages deaths = new DeathMessages(ignored -> facts, text -> text.replace('&', '§'), warnings::add);

    @Test
    void defaultPreservesVanillaButTheExplicitPermissionSuppressesIt() {
        var event = event();
        deaths.prepare(new YamlConfiguration()).run();
        deaths.onDeath(event);
        verify(event, never()).setDeathMessage(any());

        when(player.hasPermission(DeathMessages.SILENT)).thenReturn(true);
        deaths.onDeath(event);
        verify(event).setDeathMessage(null);
    }

    @Test
    void matchesCauseAndConditionAndNeverRestoresAnAlreadySuppressedMessage() {
        var root = new YamlConfiguration();
        root.set("chat.death-messages.enabled", true);
        root.set("chat.death-messages.rules.typo.when", "gamemode:hardcore");
        root.set("chat.death-messages.rules.typo.messages.fall", "Invalid rule");
        root.set("chat.death-messages.rules.arena.when", "world:arena");
        root.set("chat.death-messages.rules.arena.messages.FALL", List.of("&a{player} fell in {world} ({cause})."));
        root.set("chat.death-messages.messages.fall", "General fall");
        root.set("chat.death-messages.messages.default", "General death");
        var world = mock(World.class);
        when(world.getName()).thenReturn("arena");
        when(player.getWorld()).thenReturn(world);
        when(facts.world(ConditionContext.Side.SUBJECT)).thenReturn("arena");
        when(player.getName()).thenReturn("Alex");

        Runnable install = deaths.prepare(root);
        var previous = event();
        deaths.onDeath(previous);
        verify(previous, never()).setDeathMessage(any());
        install.run();
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).startsWith("chat.death-messages.rules.typo.when:"));

        var arena = event();
        deaths.onDeath(arena);
        verify(arena).setDeathMessage("§aAlex fell in arena (fall).");
        when(facts.world(ConditionContext.Side.SUBJECT)).thenReturn("world");
        var normal = event();
        deaths.onDeath(normal);
        verify(normal).setDeathMessage("General fall");

        var unknownCause = event();
        when(player.getLastDamageCause()).thenReturn(null);
        deaths.onDeath(unknownCause);
        verify(unknownCause).setDeathMessage("General death");

        var suppressed = event();
        when(suppressed.getDeathMessage()).thenReturn(null);
        deaths.onDeath(suppressed);
        verify(suppressed, never()).setDeathMessage(any());
    }

    private PlayerDeathEvent event() {
        var damage = mock(EntityDamageEvent.class);
        when(damage.getCause()).thenReturn(EntityDamageEvent.DamageCause.FALL);
        when(player.getLastDamageCause()).thenReturn(damage);
        var event = mock(PlayerDeathEvent.class);
        when(event.getEntity()).thenReturn(player);
        when(event.getDeathMessage()).thenReturn("Vanilla death");
        return event;
    }
}
