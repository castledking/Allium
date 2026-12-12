package codes.castled.allium.creative;

import codes.castled.allium.scheduler.BoundedPools;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CreativePlayerModesTest {
    @Test
    void creativeLogoutSurvivesRestartAndLaterSurvivalLogoutRemovesIt(@TempDir Path dir) {
        Path file = dir.resolve("player-gamemodes.yml");
        UUID id = UUID.randomUUID();
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("Builder");
        when(player.getGameMode()).thenReturn(GameMode.CREATIVE);

        CreativePlayerModes modes = open(file);
        assertTrue(modes.recentCreative(Set.of(), 500).isEmpty());
        modes.onQuit(new PlayerQuitEvent(player, ""));
        assertEquals(List.of(id), modes.recentCreative(Set.of(), 500).stream().map(CreativePlayerModes.Logout::id).toList());
        assertTrue(modes.recentCreative(Set.of(id), 500).isEmpty());
        modes.close(List.of());

        modes = open(file);
        assertEquals(List.of("Builder"), modes.recentCreative(Set.of(), 500).stream().map(CreativePlayerModes.Logout::name).toList());
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        modes.onQuit(new PlayerQuitEvent(player, ""));
        modes.close(List.of());

        modes = open(file);
        assertTrue(modes.recentCreative(Set.of(), 500).isEmpty());
        modes.close(List.of());
    }

    private static CreativePlayerModes open(Path file) {
        return new CreativePlayerModes(file, Logger.getLogger("CreativePlayerModesTest"), BoundedPools.create("CreativeModeTest", 1, 1));
    }
}
