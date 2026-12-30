package codes.castled.allium.explosion;

import codes.castled.allium.PluginStart;
import codes.castled.allium.message.Messages;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MeteorCraterTest {
    private final PluginStart plugin = mock(PluginStart.class);
    private final RegenerationService regen = mock(RegenerationService.class);
    private final MeteorProtection protection = mock(MeteorProtection.class);
    private final World world = mock(World.class);
    private final Location center = new Location(world, 8.5, 64.5, 8.5);
    private final Block stone = block(8, 64, 8, Material.STONE);
    private final Block edge = block(11, 64, 8, Material.DIRT);
    private final Block air = block(8, 65, 8, Material.AIR);

    private Block block(int x, int y, int z, Material material) {
        Block block = mock(Block.class);
        when(block.getX()).thenReturn(x);
        when(block.getY()).thenReturn(y);
        when(block.getZ()).thenReturn(z);
        when(block.getLocation()).thenReturn(new Location(world, x, y, z));
        when(block.getType()).thenReturn(material);
        return block;
    }

    @BeforeEach
    void setup() {
        when(world.getName()).thenReturn("world");
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        when(world.getBlockAt(any(Location.class))).thenAnswer(call -> {
            Location at = call.getArgument(0);
            if (at.getBlockY() == 64 && at.getBlockZ() == 8) {
                if (at.getBlockX() == 8) return stone;
                if (at.getBlockX() == 11) return edge;
            }
            return air;
        });
        when(edge.getRelative(BlockFace.UP)).thenReturn(air);
        when(regen.settings()).thenReturn(ExplosionSettings.read(new YamlConfiguration(), message -> fail(message)));
        when(protection.query(world)).thenReturn(at -> true);
    }

    private MeteorCrater plan() {
        return MeteorCrater.plan(plugin, regen, protection, center, 3);
    }

    @Test
    void newlyProtectedAirOrSupportAtEdgeRejectsWholeStrikeWithoutMutation() {
        assertEquals(List.of(stone, edge), plan().blocks());
        when(protection.query(world)).thenReturn(at -> at.getBlockX() != 12);
        assertEquals(Messages.METEOR_PROTECTED, plan().refusal());
        assertTrue(plan().blocks().isEmpty());
        verify(stone, never()).setType(any(), anyBoolean());
        verify(edge, never()).setType(any(), anyBoolean());
    }

    @Test
    void extendedGravityColumnStopsAtProtectedLand() {
        Block sand = block(11, 65, 8, Material.SAND);
        Block next = block(11, 66, 8, Material.AIR);
        when(edge.getRelative(BlockFace.UP)).thenReturn(sand);
        when(sand.getRelative(any(BlockFace.class))).thenReturn(next);
        assertEquals(List.of(stone, edge, sand), plan().blocks());
        when(protection.query(world)).thenReturn(at -> at.getBlockX() != 11 || at.getBlockY() != 66);
        assertEquals(Messages.METEOR_PROTECTED, plan().refusal());
    }

    @Test
    void rejectsBusyCellsContainersAndUnloadedChunks() {
        when(regen.waiting(edge)).thenReturn(true);
        assertEquals(Messages.METEOR_UNAVAILABLE, plan().refusal());
        when(regen.waiting(edge)).thenReturn(false);
        when(edge.getState()).thenReturn(mock(TileState.class));
        assertEquals(Messages.METEOR_UNAVAILABLE, plan().refusal());
        when(world.isChunkLoaded(0, 0)).thenReturn(false);
        assertEquals(Messages.METEOR_UNAVAILABLE, plan().refusal());
    }

    @Test
    void shockwaveIsFiniteAtCenterAndFallsOffWithDistance() {
        Vector center = MeteorService.impulse(new Vector(), 8, 2);
        assertEquals(new Vector(0, 1.3, 0), center);
        Vector side = MeteorService.impulse(new Vector(-4, 0, 0), 8, 2);
        assertEquals(new Vector(-1, .65, 0), side);
        assertEquals(new Vector(), MeteorService.impulse(new Vector(8, 0, 0), 8, 2));
        assertEquals(new Vector(), MeteorService.impulse(new Vector(2, 0, 0), 8, 0));
    }
}
