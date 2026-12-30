package codes.castled.allium.teleport;

import codes.castled.allium.PluginStart;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.ServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import codes.castled.allium.scheduler.TaskScheduler;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockSupport;
import org.bukkit.block.data.BlockData;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DestinationSafetyTest {

    private final DestinationSafety safety = new DestinationSafety();

    @Test void requestsProjectFromTheLiveHeightWithoutUsingRoofsOrSearchRadius() {
        var plugin = mock(PluginStart.class);
        var t = new Terrain();
        t.groundY = -61;
        t.put(3, 120, -3, Material.STONE);
        Location anchor = new Location(t.world, 3.4, 116.25, -2.55, -46, 20);
        assertEquals(new Location(t.world, 3.4, -60, -2.55, -46, 20),
                safety.requestLanding(plugin, anchor).orElseThrow());
        assertEquals(116.25, anchor.getY());
        anchor.setY(440);
        assertEquals(121, safety.requestLanding(plugin, anchor).orElseThrow().getY());
        assertEquals(121, safety.requestLanding(plugin, t.at(3.5,121,-2.5)).orElseThrow().getY());
    }

    @Test void requestsRefuseVoidHazardsUnloadedChunksAndUnstableGround() {
        var plugin = mock(PluginStart.class);
        var t = new Terrain();
        Location point = t.at(.5,-47,.5);
        assertTrue(safety.requestLanding(plugin, point).isEmpty());
        t.groundY = -60;
        for (Material hazard : List.of(Material.LAVA, Material.FIRE, Material.MAGMA_BLOCK, Material.SAND,
                Material.POWDER_SNOW, Material.SWEET_BERRY_BUSH, Material.OAK_FENCE)) {
            t.put(0, -50, 0, hazard);
            assertTrue(safety.requestLanding(plugin, point).isEmpty(), hazard.name());
        }
        t.unloaded.add(new ChunkPos(0,0));
        assertTrue(safety.requestLanding(plugin, point).isEmpty());
        verify(t.world, never()).getChunkAt(anyInt(), anyInt());
    }

    @Test void requestsCanUsePartialSurfacesAndRecenterOnEdgesWithoutLoadingNeighbors() {
        var plugin = mock(PluginStart.class);
        var t = new Terrain();
        t.put(15,60,1,Material.STONE_SLAB);
        t.unloaded.add(new ChunkPos(1,0));
        assertEquals(t.at(15.5,60.5,1.5), safety.requestLanding(plugin, t.at(15.9,64,1.6)).orElseThrow());
        assertEquals(t.at(15.4,60.5,1.4), safety.requestLanding(plugin, t.at(15.4,60.5,1.4)).orElseThrow());
        t.put(15,60,1,Material.WATER);
        assertEquals(61, safety.requestLanding(plugin, t.at(15.5,65,1.5)).orElseThrow().getY());
        t.waterLevel = 8;
        assertTrue(safety.requestLanding(plugin, t.at(15.5,65,1.5)).isEmpty());
        t.borderRadius = 15;
        assertTrue(safety.requestLanding(plugin, t.at(15.5,65,1.5)).isEmpty());
    }

    @Test
    void regionalSafetyRejectsAHazardAcrossTheChunkBoundary() {
        var terrain = new Terrain();
        terrain.groundY = 63;
        terrain.put(16, 64, 0, Material.LAVA);
        var plugin = mock(PluginStart.class);
        var scheduler = mock(TaskScheduler.class);
        when(plugin.getScheduler()).thenReturn(scheduler);
        var left = mock(ServerThread.class);
        var right = mock(ServerThread.class);
        var queued = new HashMap<ServerThread, Runnable>();
        when(scheduler.runOn(any(), any(), any(), eq(0L))).thenAnswer(call -> {
            queued.put(call.getArgument(0), call.getArgument(1));
            return TaskHandle.NONE;
        });
        var loaded = CompletableFuture.completedFuture(mock(Chunk.class));
        try (var platform = mockStatic(BukkitServerThread.class)) {
            platform.when(() -> BukkitServerThread.region(plugin, terrain.world, 0, 0)).thenReturn(left);
            platform.when(() -> BukkitServerThread.region(plugin, terrain.world, 1, 0)).thenReturn(right);
            platform.when(() -> BukkitServerThread.loadRegionalChunk(terrain.world, 0, 0, false)).thenReturn(loaded);
            platform.when(() -> BukkitServerThread.loadRegionalChunk(terrain.world, 1, 0, false)).thenReturn(loaded);
            var point = terrain.at(15.9, 64, .5);
            var checked = safety.resolveRegional(plugin, point, rules(false, 0, 0, true, true, false));
            assertTrue(terrain.reads.isEmpty());
            queued.remove(left).run();
            assertFalse(checked.isDone());
            assertTrue(terrain.reads.stream().allMatch(block -> block.x() == 15));
            terrain.reads.clear();
            queued.remove(right).run();
            assertTrue(checked.join().destination().isEmpty());
            assertFalse(checked.join().ungenerated());
            assertTrue(terrain.reads.stream().allMatch(block -> block.x() == 16));
        }
    }

    @Test void enabledFlightAcceptsClearAirButStillRejectsLavaAndSuffocation(){
        Terrain terrain=new Terrain();Location air=terrain.at(.5,100,.5);var base=rules(false,0,0,true,true,false);
        assertTrue(safety.resolve(air,base).isEmpty());assertEquals(air,safety.resolve(air,base.forMover(true,false)).orElseThrow());
        terrain.put(0,100,0,Material.LAVA);assertTrue(safety.resolve(air,base.forMover(true,false)).isEmpty());
        terrain.put(0,100,0,Material.STONE);assertTrue(safety.resolve(air,base.forMover(true,false)).isEmpty());
    }
    @Test void unsafeGrantBypassesHazardsButNeverInvalidCoordinatesBordersOrUnloadedChunks(){
        Terrain terrain=new Terrain();Location point=terrain.at(.5,100,.5);terrain.put(0,100,0,Material.LAVA);var unsafe=rules(false,0,0,true,true,false).forMover(false,true);
        assertEquals(point,safety.resolve(point,unsafe).orElseThrow());assertTrue(safety.resolve(terrain.at(Double.NaN,100,.5),unsafe).isEmpty());
        terrain.borderRadius=1;assertTrue(safety.resolve(terrain.at(2,100,.5),unsafe).isEmpty());terrain.unloaded.add(new ChunkPos(0,0));assertTrue(safety.resolve(point,unsafe).isEmpty());
    }
    @Test
    void safeDestinationRetainsExactCoordinatesAndAnglesAndReturnsACopy() {
        Terrain terrain = new Terrain();
        terrain.groundY = 63;
        Location requested = new Location(terrain.world, 0.5, 64, 0.5, -75.25f, 20.5f);
        Location resolved = safety.resolve(requested, rules(false, 0, 0, true, true, false)).orElseThrow();
        assertEquals(requested, resolved);
        assertNotSame(requested, resolved);
        resolved.setX(99);
        assertEquals(0.5, requested.getX());
    }

    @Test
    void roofAboveThePlayerDoesNotCountAsGroundBelowEvenWhenFallsAreAllowed() {
        Terrain terrain = new Terrain();
        terrain.put(0, 80, 0, Material.STONE);
        when(terrain.world.getHighestBlockYAt(anyInt(), anyInt())).thenReturn(80);
        assertTrue(safety.resolve(terrain.at(0.5, 64, 0.5), rules(false, 0, 0, false, true, false)).isEmpty());
        verify(terrain.world, never()).getHighestBlockYAt(anyInt(), anyInt());
        assertTrue(terrain.reads.stream().allMatch(pos -> pos.y >= 48 && pos.y <= 65), "void proof is bounded and downward");
    }

    @Test
    void optionalFallsStillNeedEvidenceOfALandingWithinSixteenBlocksWhenAvoidingVoid() {
        Terrain terrain = new Terrain();
        Location destination = terrain.at(0.5, 64, 0.5);
        TeleportSettings allowFalls = rules(false, 0, 0, false, true, false);
        terrain.put(0, 48, 0, Material.STONE);
        assertTrue(safety.resolve(destination, allowFalls).isPresent(), "landing at the scan limit is known");
        terrain.put(0, 48, 0, Material.AIR);
        terrain.put(0, 47, 0, Material.STONE);
        assertTrue(safety.resolve(destination, allowFalls).isEmpty(), "a deeper landing is uncertain");
        assertTrue(safety.resolve(destination, rules(false, 0, 0, false, false, false)).isPresent(), "both fall checks can be explicitly disabled");
    }

    @Test
    void defaultFallPolicyRequiresAnImmediateSturdyNonGravityFloorAtEveryCorner() {
        Terrain terrain = new Terrain();
        terrain.groundY = 63;
        Location boundary = terrain.at(0.85, 64, 0.5);
        TeleportSettings settings = rules(false, 0, 0, true, true, false);
        assertTrue(safety.resolve(boundary, settings).isPresent());
        terrain.put(1, 63, 0, Material.AIR);
        assertTrue(safety.resolve(boundary, settings).isEmpty(), "one unsupported body corner is unsafe");
        terrain.put(1, 63, 0, Material.SAND);
        assertTrue(safety.resolve(boundary, settings).isPresent(), "grounded sand resting on solid ground is safe");
        terrain.put(1, 62, 0, Material.AIR);
        assertTrue(safety.resolve(boundary, settings).isEmpty(), "floating sand over air is not a stable landing");
        terrain.put(1, 62, 0, Material.STONE);
        terrain.put(1, 63, 0, Material.OAK_FENCE);
        assertTrue(safety.resolve(boundary, settings).isEmpty(), "a solid material alone does not prove full top support");
        terrain.put(1, 63, 0, Material.WATER);
        assertTrue(safety.resolve(boundary, settings).isPresent(), "water surface breaks falls safely");
    }

    @Test
    void hazardsAndCollisionAreCheckedAcrossTheBodyIncludingItsThirdVerticalBlockLayer() {
        for (Material hazard : new Material[]{Material.LAVA, Material.FIRE, Material.SOUL_FIRE, Material.CAMPFIRE,
                Material.SOUL_CAMPFIRE, Material.MAGMA_BLOCK, Material.CACTUS, Material.POWDER_SNOW}) {
            for (int y : new int[]{63, 64, 65}) {
                Terrain terrain = new Terrain();
                terrain.groundY = 63;
                terrain.put(1, y, 1, hazard);
                assertTrue(safety.resolve(terrain.at(0.85, 64, 0.85), rules(false, 0, 0, true, true, false)).isEmpty(), hazard + " at " + y);
            }
        }
        Terrain headCollision = new Terrain();
        headCollision.groundY = 63;
        headCollision.put(1, 66, 1, Material.STONE);
        assertTrue(safety.resolve(headCollision.at(0.85, 64.25, 0.85), rules(false, 0, 0, true, true, false)).isEmpty(),
                "a player at fractional Y reaches into a third block layer");
        headCollision.put(1, 66, 1, Material.AIR);
        headCollision.put(1, 64, 1, Material.STONE);
        assertTrue(safety.resolve(headCollision.at(0.85, 64.25, 0.85), rules(false, 0, 0, true, true, false)).isEmpty(), "feet overlap matters too");
    }

    @Test
    void hazardPolicyAloneCoversAllFourCornersIncludingNegativeCoordinates() {
        TeleportSettings avoidHazards = new TeleportSettings(0, 0, 100, false, true, false, 0, 0,
                true, false, false, false, false, Map.of());
        TeleportSettings allowHazards = new TeleportSettings(0, 0, 100, false, true, false, 0, 0,
                false, false, false, false, false, Map.of());
        for (int x : new int[]{-1, 0}) {
            for (int z : new int[]{-1, 0}) {
                for (int y : new int[]{63, 64, 65, 66}) {
                    Terrain terrain = new Terrain();
                    terrain.put(x, y, z, y == 63 ? Material.MAGMA_BLOCK : Material.SOUL_FIRE);
                    Location destination = terrain.at(0, 64.25, 0);
                    assertTrue(safety.resolve(destination, avoidHazards).isEmpty(), "hazard in body/floor at " + new Pos(x, y, z));
                    assertTrue(safety.resolve(destination, allowHazards).isPresent(), "hazard policy can be explicitly disabled");
                }
            }
        }
    }

    @Test
    void legacyBlockIntersectionBorderCannotAuthorizeACrossingPlayerFootprint() {
        Terrain terrain = new Terrain();
        terrain.borderRadius = 10.25;
        terrain.groundY = 63;
        when(terrain.border.isInside(any(Location.class))).thenReturn(true); // Old block-intersection result.
        assertTrue(safety.resolve(terrain.at(9.9, 64, 0.5), rules(false, 0, 0, true, true, false)).isPresent());
        assertTrue(safety.resolve(terrain.at(10.0, 64, 0.5), rules(false, 0, 0, true, true, false)).isEmpty());
        assertTrue(safety.resolve(terrain.at(-10.0, 64, 0.5), rules(false, 0, 0, true, true, false)).isEmpty());
    }

    @Test
    void buildHeightAndBorderContainTheEntirePlayerEvenWhenSafetyIsDisabled() {
        Terrain terrain = new Terrain();
        TeleportSettings disabled = new TeleportSettings(0, 0, 100, false, false, false, 0, 0,
                false, false, false, false, false, Map.of());
        assertTrue(safety.resolve(terrain.at(0.5, -64, 0.5), disabled).isPresent());
        assertTrue(safety.resolve(terrain.at(0.5, -64.01, 0.5), disabled).isEmpty());
        assertTrue(safety.resolve(terrain.at(0.5, 318.2, 0.5), disabled).isPresent());
        assertTrue(safety.resolve(terrain.at(0.5, 318.21, 0.5), disabled).isEmpty());
        terrain.borderRadius = 10;
        assertTrue(safety.resolve(terrain.at(9.6, 64, 0.5), disabled).isPresent());
        assertTrue(safety.resolve(terrain.at(9.8, 64, 0.5), disabled).isEmpty(), "a center inside the border is insufficient");
        assertTrue(terrain.reads.isEmpty(), "disabled safety still enforces bounds without reading blocks");
    }

    @Test
    void searchSelectsTheNearestSafeCandidateRatherThanPreferringTheOriginalColumn() {
        Terrain terrain = new Terrain();
        terrain.put(0, 63, 0, Material.LAVA);
        terrain.put(0, 65, 0, Material.STONE); // safe at Y=66, distance 2
        terrain.put(1, 63, 0, Material.STONE); // safe to the east, distance 1
        Location destination = new Location(terrain.world, 0.5, 64, 0.5, 33, -12);
        Location resolved = safety.resolve(destination, rules(true, 1, 2, true, true, false)).orElseThrow();
        assertEquals(1.5, resolved.getX());
        assertEquals(64, resolved.getY());
        assertEquals(0.5, resolved.getZ());
        assertEquals(33, resolved.getYaw());
        assertEquals(-12, resolved.getPitch());
        assertEquals(0.5, destination.getX());
    }

    @Test
    void adjustmentHonorsHorizontalAndVerticalBoundsAndItsDisableSwitch() {
        Terrain terrain = new Terrain();
        terrain.put(2, 63, 0, Material.STONE);
        Location destination = terrain.at(0.5, 64, 0.5);
        assertTrue(safety.resolve(destination, rules(false, 2, 2, true, true, false)).isEmpty());
        assertTrue(safety.resolve(destination, rules(true, 1, 0, true, true, false)).isEmpty());
        assertEquals(2.5, safety.resolve(destination, rules(true, 2, 0, true, true, false)).orElseThrow().getX());
        Terrain vertical = new Terrain();
        vertical.put(0, 65, 0, Material.STONE);
        assertTrue(safety.resolve(vertical.at(0.5, 64, 0.5), rules(true, 0, 1, true, true, false)).isEmpty());
        assertEquals(66, safety.resolve(vertical.at(0.5, 64, 0.5), rules(true, 0, 2, true, true, false)).orElseThrow().getY());
    }

    @Test
    void existingChunksAreLoadedFromDiskForTheDestinationAndTheSearch() {
        // Homes and warps are usually in unloaded chunks; refusing them made /home fail everywhere.
        Terrain terrain = new Terrain();
        terrain.groundY = 63;
        terrain.unloaded.add(new ChunkPos(5, 5));
        terrain.onDisk.add(new ChunkPos(5, 5));
        Location home = terrain.at(5 * 16 + 8.5, 64, 5 * 16 + 8.5);
        assertTrue(safety.resolve(home, rules(true, 2, 2, true, true, false)).isPresent());
        verify(terrain.world, times(1)).getChunkAt(5, 5);
        assertFalse(safety.ungenerated(home, rules(true, 2, 2, true, true, false)));
        // A neighbor on disk is loaded for the search; one that was never generated is not created.
        Terrain edge = new Terrain();
        edge.unloaded.add(new ChunkPos(1, 0));
        edge.onDisk.add(new ChunkPos(1, 0));
        edge.unloaded.add(new ChunkPos(1, -1));
        edge.put(16, 63, 0, Material.STONE);
        assertEquals(16.5, safety.resolve(edge.at(15.5, 64, 0.5), rules(true, 1, 1, true, true, false)).orElseThrow().getX());
        verify(edge.world, times(1)).getChunkAt(1, 0);
        verify(edge.world, never()).getChunkAt(1, -1);
    }

    @Test
    void neverGeneratedTerrainIsRefusedWithItsOwnReason() {
        Terrain terrain = new Terrain();
        terrain.groundY = 63;
        terrain.unloaded.add(new ChunkPos(9, 9));
        Location far = terrain.at(9 * 16 + 4.5, 64, 9 * 16 + 4.5);
        assertTrue(safety.ungenerated(far, rules(true, 2, 2, true, true, false)));
        assertTrue(safety.resolve(far, rules(true, 2, 2, true, true, false)).isEmpty());
        verify(terrain.world, never()).getChunkAt(anyInt(), anyInt());
        assertFalse(safety.ungenerated(far, rules(true, 2, 2, true, true, true)), "load-destination-chunk allows generating it");
    }

    @Test
    void searchAndBodyChecksNeverReadOrLoadAnUnloadedNeighbor() {
        Terrain terrain = new Terrain();
        terrain.groundY = 63;
        terrain.unloaded.add(new ChunkPos(1, 0));
        assertTrue(safety.resolve(terrain.at(15.85, 64, 0.5), rules(false, 0, 0, true, true, false)).isEmpty());
        assertTrue(terrain.reads.stream().noneMatch(pos -> pos.x >= 16));
        assertTrue(safety.resolve(terrain.at(15.5, 64, 0.5), rules(false, 0, 0, true, true, false)).isPresent());
        verify(terrain.world, never()).getChunkAt(anyInt(), anyInt());
        Terrain onlyNeighborSafe = new Terrain();
        onlyNeighborSafe.unloaded.add(new ChunkPos(1, 0));
        onlyNeighborSafe.put(16, 63, 0, Material.STONE);
        assertTrue(safety.resolve(onlyNeighborSafe.at(15.5, 64, 0.5), rules(true, 1, 1, true, true, true)).isEmpty());
        verify(onlyNeighborSafe.world, never()).getChunkAt(anyInt(), anyInt());
    }

    @Test
    void onlyTheBaseChunkMayBeExplicitlyLoadedOnceWhenEnabled() {
        Terrain terrain = new Terrain();
        terrain.groundY = 63;
        terrain.unloaded.add(new ChunkPos(0, 0));
        Location destination = terrain.at(0.5, 64, 0.5);
        assertTrue(safety.resolve(destination, rules(false, 0, 0, true, true, false)).isEmpty());
        verify(terrain.world, never()).getChunkAt(anyInt(), anyInt());
        assertTrue(terrain.reads.isEmpty());
        assertTrue(safety.resolve(destination, rules(false, 0, 0, true, true, true)).isPresent());
        verify(terrain.world, times(1)).getChunkAt(0, 0);
        Terrain failedLoad = new Terrain();
        failedLoad.unloaded.add(new ChunkPos(0, 0));
        failedLoad.loadSucceeds = false;
        assertTrue(safety.resolve(failedLoad.at(0.5, 64, 0.5), rules(true, 1, 1, true, true, true)).isEmpty());
        assertTrue(failedLoad.reads.isEmpty());
        verify(failedLoad.world, times(1)).getChunkAt(0, 0);
        Terrain throwingLoad = new Terrain();
        throwingLoad.unloaded.add(new ChunkPos(0, 0));
        doThrow(new IllegalStateException("chunk unavailable")).when(throwingLoad.world).getChunkAt(0, 0);
        assertTrue(safety.resolve(throwingLoad.at(0.5, 64, 0.5), rules(false, 0, 0, true, true, true)).isEmpty());
        assertTrue(throwingLoad.reads.isEmpty());
    }

    @Test
    void negativeChunkBoundariesAreCheckedBeforeAnyBlockReads() {
        Terrain terrain = new Terrain();
        terrain.groundY = 63;
        terrain.unloaded.add(new ChunkPos(-1, 0));
        assertTrue(safety.resolve(terrain.at(0.15, 64, 0.5), rules(false, 0, 0, true, true, false)).isEmpty());
        assertTrue(terrain.reads.isEmpty());
        assertTrue(safety.resolve(terrain.at(0.5, 64, 0.5), rules(false, 0, 0, true, true, false)).isPresent());
        verify(terrain.world, never()).getChunkAt(anyInt(), anyInt());
    }

    @Test
    void allowedFallsDoNotCrossKnownHazardsOrAcceptPartialLandingSupport() {
        Terrain terrain = new Terrain();
        terrain.put(0, 60, 0, Material.STONE);
        terrain.put(0, 62, 0, Material.LAVA);
        TeleportSettings allowFalls = rules(false, 0, 0, false, true, false);
        Location destination = terrain.at(0.5, 64, 0.5);
        assertTrue(safety.resolve(destination, allowFalls).isEmpty(), "known lava before the landing is unsafe");
        terrain.put(0, 62, 0, Material.OAK_FENCE);
        assertTrue(safety.resolve(destination, allowFalls).isEmpty(), "uncertain partial obstruction fails closed");
        terrain.put(0, 62, 0, Material.AIR);
        assertTrue(safety.resolve(destination, allowFalls).isPresent());
    }

    @Test
    void invalidLocationsAreRejectedBeforeChunkAccessAndFloorScansStayWithinTheWorld() {
        Terrain terrain = new Terrain();
        TeleportSettings settings = rules(false, 0, 0, false, true, true);
        assertTrue(safety.resolve(null, settings).isEmpty());
        assertTrue(safety.resolve(new Location(null, 0, 64, 0), settings).isEmpty());
        for (double coordinate : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MAX_VALUE}) {
            assertTrue(safety.resolve(terrain.at(coordinate, 64, 0.5), settings).isEmpty());
            assertTrue(safety.resolve(terrain.at(0.5, coordinate, 0.5), settings).isEmpty());
            assertTrue(safety.resolve(terrain.at(0.5, 64, coordinate), settings).isEmpty());
        }
        assertTrue(safety.resolve(new Location(terrain.world, 0.5, 64, 0.5, Float.NaN, 0), settings).isEmpty());
        assertTrue(safety.resolve(new Location(terrain.world, 0.5, 64, 0.5, 0, Float.POSITIVE_INFINITY), settings).isEmpty());
        verify(terrain.world, never()).getChunkAt(anyInt(), anyInt());
        assertTrue(safety.resolve(terrain.at(0.5, -63, 0.5), settings).isEmpty());
        assertTrue(terrain.reads.stream().allMatch(pos -> pos.y >= -64 && pos.y < 320));
    }

    private static TeleportSettings rules(boolean adjust, int radius, int vertical, boolean falls, boolean voids, boolean loadChunk) {
        return new TeleportSettings(0, 0, 100, false, true, adjust, radius, vertical,
                true, voids, true, falls, loadChunk, Map.of());
    }

    private record Pos(int x, int y, int z) { }
    private record ChunkPos(int x, int z) { }

    /** Explicit sparse terrain with a configurable ground plane, rather than mocked safety results. */
    private static final class Terrain {
        final World world = mock(World.class);
        final WorldBorder border = mock(WorldBorder.class);
        final Map<Pos, Material> blocks = new HashMap<>();
        final Set<ChunkPos> unloaded = new HashSet<>();
        /** Unloaded chunks that exist on disk, so a teleport may load them. */
        final Set<ChunkPos> onDisk = new HashSet<>();
        final List<Pos> reads = new ArrayList<>();
        int groundY = -1000;
        int waterLevel;
        double borderRadius = 30_000_000;
        boolean loadSucceeds = true;

        Terrain() {
            when(border.getCenter()).thenReturn(new Location(world, 0, 64, 0));
            when(border.getSize()).thenAnswer(call -> borderRadius * 2);
            when(world.getMinHeight()).thenReturn(-64);
            when(world.getMaxHeight()).thenReturn(320);
            when(world.getWorldBorder()).thenReturn(border);
            when(border.isInside(any(Location.class))).thenAnswer(call -> {
                Location point = call.getArgument(0);
                return Math.abs(point.getX()) < borderRadius && Math.abs(point.getZ()) < borderRadius;
            });
            when(world.isChunkLoaded(anyInt(), anyInt())).thenAnswer(call ->
                    !unloaded.contains(new ChunkPos(call.getArgument(0), call.getArgument(1))));
            when(world.isChunkGenerated(anyInt(), anyInt())).thenAnswer(call -> {
                ChunkPos chunk = new ChunkPos(call.getArgument(0), call.getArgument(1));
                return !unloaded.contains(chunk) || onDisk.contains(chunk);
            });
            when(world.getChunkAt(anyInt(), anyInt())).thenAnswer(call -> {
                if (loadSucceeds) unloaded.remove(new ChunkPos(call.getArgument(0), call.getArgument(1)));
                return null;
            });
            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
                Pos pos = new Pos(call.getArgument(0), call.getArgument(1), call.getArgument(2));
                assertTrue(pos.y >= -64 && pos.y < 320, "read outside build height: " + pos);
                assertFalse(unloaded.contains(new ChunkPos(pos.x >> 4, pos.z >> 4)), "read unloaded block: " + pos);
                reads.add(pos);
                Material material = blocks.getOrDefault(pos, pos.y <= groundY ? Material.STONE : Material.AIR);
                boolean sturdy = material == Material.STONE || material == Material.SAND;
                boolean passable = switch (material) {
                    case AIR, WATER, LAVA, FIRE, SOUL_FIRE, POWDER_SNOW -> true;
                    default -> false;
                };
                Block block = mock(Block.class);
                when(block.getType()).thenReturn(material);
                when(block.isPassable()).thenReturn(passable);
                if (material == Material.STONE_SLAB || material == Material.OAK_FENCE) {
                    var shape = mock(org.bukkit.util.VoxelShape.class);
                    double top = material == Material.STONE_SLAB ? .5 : 1.5;
                    when(shape.getBoundingBoxes()).thenReturn(List.of(new org.bukkit.util.BoundingBox(0,0,0,1,top,1)));
                    when(block.getCollisionShape()).thenReturn(shape);
                }
                BlockData data = mock(BlockData.class);
                if (material == Material.WATER) {
                    var water = mock(org.bukkit.block.data.Levelled.class);
                    when(water.getLevel()).thenReturn(waterLevel);
                    data = water;
                }
                when(data.isFaceSturdy(BlockFace.UP, BlockSupport.FULL)).thenReturn(sturdy);
                when(block.getBlockData()).thenReturn(data);
                return block;
            });
        }

        Location at(double x, double y, double z) {
            return new Location(world, x, y, z);
        }

        void put(int x, int y, int z, Material material) {
            blocks.put(new Pos(x, y, z), material);
        }
    }
}
