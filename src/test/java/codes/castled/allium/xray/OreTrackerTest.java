package codes.castled.allium.xray;

import codes.castled.allium.PluginStart;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OreTrackerTest {
    @Test
    void recordsOneVeinAcrossVariantsAndRemembersWhichOresWerePlaced() {
        XraySettings settings = bundledSettings();
        PluginStart plugin = mock(PluginStart.class);
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        Chunk chunk = mock(Chunk.class);
        when(world.getChunkAt(0, 0)).thenReturn(chunk);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(chunk.getPersistentDataContainer()).thenReturn(data);
        var saved = new AtomicReference<int[]>();
        when(data.get(any(NamespacedKey.class), eq(PersistentDataType.INTEGER_ARRAY))).thenAnswer(call -> saved.get());
        doAnswer(call -> { saved.set(call.getArgument(2)); return null; }).when(data)
                .set(any(NamespacedKey.class), eq(PersistentDataType.INTEGER_ARRAY), any(int[].class));
        doAnswer(call -> { saved.set(null); return null; }).when(data).remove(any(NamespacedKey.class));
        Block stone = mock(Block.class);
        when(stone.getType()).thenReturn(Material.DEEPSLATE);
        Map<OreMarks.Pos, Block> blocks = new HashMap<>();
        Block ore = block(world, 14, -48, 3, Material.DIAMOND_ORE);
        Block variant = block(world, 15, -47, 4, Material.DEEPSLATE_DIAMOND_ORE);
        for (Block member : List.of(ore, variant)) blocks.put(OreMarks.Pos.of(member), member);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(call -> blocks.getOrDefault(
                new OreMarks.Pos(call.getArgument(0), call.getArgument(1), call.getArgument(2)), stone));
        Player player = mock(Player.class);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("Alex");

        var records = new ArrayList<OreTracker.Detection>();
        var tracker = new OreTracker(plugin, () -> settings, records::add);
        tracker.broken(new BlockBreakEvent(ore, player));
        blocks.remove(OreMarks.Pos.of(ore));
        assertEquals(2, records.get(0).mining().found());
        assertEquals(1, records.get(0).mining().mined());
        verify(world, never()).getChunkAt(eq(1), anyInt());

        // Recreate the listener before breaking the second block. Chunk data is authoritative.
        tracker = new OreTracker(plugin, () -> settings, records::add);
        tracker.broken(new BlockBreakEvent(variant, player));
        assertEquals(0, records.get(1).mining().found());
        assertEquals(1, records.get(1).mining().mined());

        var placement = mock(BlockPlaceEvent.class);
        when(placement.getBlockPlaced()).thenReturn(variant);
        tracker.placed(placement);
        new OreTracker(plugin, () -> settings, records::add).broken(new BlockBreakEvent(variant, player));
        assertEquals(2, records.size(), "player-placed ore is still excluded after recreating the listener");
        assertNull(saved.get(), "the broken blocks no longer need marks");
    }

    @Test
    void rapidFindsAlertOnCrossingTheThreshold() {
        var mining = new OreHistory.Mining(UUID.randomUUID(), "Alex", "diamond", 1, 4,
                new OreHistory.Site("world", 0, 0, 0), 10_000, false);
        assertFalse(XrayService.crossesThreshold(mining, new OreHistory.Window(19, 1_000), 20));
        assertTrue(XrayService.crossesThreshold(mining, new OreHistory.Window(22, 1_000), 20));
        assertFalse(XrayService.crossesThreshold(mining, new OreHistory.Window(24, 1_000), 20));
    }

    private static XraySettings bundledSettings() {
        var in = OreTrackerTest.class.getResourceAsStream("/modules/xray.yml");
        assertNotNull(in);
        return XraySettings.read(YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8)));
    }

    private static Block block(World world, int x, int y, int z, Material type) {
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(x);
        when(block.getY()).thenReturn(y);
        when(block.getZ()).thenReturn(z);
        when(block.getType()).thenReturn(type);
        return block;
    }
}
