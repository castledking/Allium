package codes.castled.allium.legacy;

import codes.castled.allium.condition.Condition;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LegacyConditionContextTest {

    @Test
    void readsPermissionsWorldGameModeAfkAndVanish() {
        Player steve = mock(Player.class);
        World nether = mock(World.class);
        when(nether.getName()).thenReturn("world_nether");
        when(steve.getWorld()).thenReturn(nether);
        when(steve.getGameMode()).thenReturn(GameMode.CREATIVE);
        when(steve.getName()).thenReturn("Steve");
        when(steve.hasPermission("group.vip")).thenReturn(true);
        LegacyConditionContext awake = new LegacyConditionContext(steve, player -> false, player -> false);
        LegacyConditionContext away = new LegacyConditionContext(steve, player -> true, player -> true);

        assertTrue(Condition.parse("permission:group.vip && world:world_nether && gamemode:creative").test(awake));
        assertTrue(Condition.parse("!afk && !vanished").test(awake));
        assertTrue(Condition.parse("afk && vanished").test(away));
        assertTrue(Condition.parse("%player_name% == Steve").test(awake));
        assertFalse(Condition.parse("region:spawn").test(awake), "Legacy has no regions");
        assertFalse(Condition.parse("%vault_eco_balance% > 0").test(awake), "nor PlaceholderAPI");
    }
}
