package codes.castled.allium.explosion;

import codes.castled.allium.PluginStart;
import codes.castled.allium.protection.ProtectionService;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MeteorProtectionTest {
    private final PluginStart plugin = mock(PluginStart.class);
    private final PluginManager plugins = mock(PluginManager.class);
    private final ProtectionService claims = mock(ProtectionService.class);
    private final World world = mock(World.class);
    private final Location at = new Location(world, -0.2, 64.5, 8.0);
    private final MeteorProtection protection = new MeteorProtection(plugin);

    @BeforeEach
    void setUp() {
        Server server = mock(Server.class);
        when(server.getPluginManager()).thenReturn(plugins);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getProtectionService()).thenReturn(claims);
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"GriefPrevention", "GriefPrevention3D"})
    void requiresUnclaimedLandEvenWhenABuilderIsTrusted(String name) {
        Plugin gp = mock(Plugin.class);
        when(plugins.getPlugin(name)).thenReturn(gp);
        assertFalse(protection.allows(at), "installed but disabled");
        when(gp.isEnabled()).thenReturn(true);
        assertFalse(protection.allows(at), "no working hook");
        when(claims.hookNames()).thenReturn(List.of("GriefPrevention"));
        when(claims.claimed(at)).thenReturn(true);
        assertFalse(protection.allows(at));
        assertTrue(protection.allows(at.clone().subtract(0, 1, 0)), "queries actual Y for 3D claims");
        when(claims.claimed(at)).thenThrow(new IllegalStateException("offline"));
        assertFalse(protection.allows(at));
    }

    @Test
    void checksInstalledPluginsAgainAtImpactAndDeniesUnavailableWorldGuard() {
        assertTrue(protection.allows(at));
        assertFalse(protection.query(world).test(new Location(mock(World.class), -1, 64, 8)));
        Plugin guard = mock(Plugin.class);
        when(plugins.getPlugin("WorldGuard")).thenReturn(guard);
        assertFalse(protection.allows(at));
        when(guard.isEnabled()).thenReturn(true);
        assertFalse(protection.allows(at), "plugin enabled but classes missing");
        verify(plugin.logger(), times(1)).warning(anyString());
    }

    @Test
    void unrelatedWorldDefaultsLeaveWildernessOpenAndNamedRegionsProtected() throws Exception {
        RegionManager manager = mock(RegionManager.class);
        try (var guard = mockStatic(Guard.class)) {
            guard.when(Guard::getInstance).thenReturn(new Guard(manager));
            assertTrue(MeteorProtection.worldGuard(world, Guard.class, Adapter.class, Position.class).allows(at));
            when(manager.getRegion("__global__")).thenReturn(new Region(Map.of(), false));
            assertTrue(MeteorProtection.worldGuard(world, Guard.class, Adapter.class, Position.class).allows(at));
            when(manager.getRegion("__global__")).thenReturn(new Region(Map.of(new Flag("fall-damage"), State.ALLOW), false));
            var check = MeteorProtection.worldGuard(world, Guard.class, Adapter.class, Position.class);
            assertTrue(check.allows(at));
            when(manager.getApplicableRegionsIDs(new Position(-1, 64, 8))).thenReturn(List.of("spawn"));
            assertFalse(check.allows(at), "fresh spatial query, with floor for negative coordinates");
            assertTrue(check.allows(at.clone().add(1, 0, 0)));
            guard.when(Guard::getInstance).thenReturn(new Guard(null));
            assertThrows(IllegalStateException.class,
                    () -> MeteorProtection.worldGuard(world, Guard.class, Adapter.class, Position.class));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"passthrough", "build", "block-break", "block-place", "other-explosion"})
    void checksWorldWideRestrictionsAgainAtImpact(String name) throws Exception {
        RegionManager manager = mock(RegionManager.class);
        try (var guard = mockStatic(Guard.class)) {
            guard.when(Guard::getInstance).thenReturn(new Guard(manager));
            Flag flag = new Flag(name);
            when(manager.getRegion("__global__")).thenReturn(new Region(Map.of(flag, State.ALLOW), false));
            assertTrue(MeteorProtection.worldGuard(world, Guard.class, Adapter.class, Position.class).allows(at));
            when(manager.getRegion("__global__")).thenReturn(new Region(Map.of(flag, State.DENY), false));
            assertFalse(MeteorProtection.worldGuard(world, Guard.class, Adapter.class, Position.class).allows(at));
        }
    }

    @Test
    void globalMembershipProtectsUnlessPassthroughIsExplicitlyAllowed() throws Exception {
        RegionManager manager = mock(RegionManager.class);
        try (var guard = mockStatic(Guard.class)) {
            guard.when(Guard::getInstance).thenReturn(new Guard(manager));
            when(manager.getRegion("__global__")).thenReturn(new Region(Map.of(), true));
            assertFalse(MeteorProtection.worldGuard(world, Guard.class, Adapter.class, Position.class).allows(at));
            when(manager.getRegion("__global__")).thenReturn(new Region(Map.of(
                    new Flag("passthrough"), State.ALLOW, new Flag("fall-damage"), State.DENY), true));
            assertTrue(MeteorProtection.worldGuard(world, Guard.class, Adapter.class, Position.class).allows(at));
        }
    }

    // Mirror the optional API at the reflection boundary, without loading WorldEdit on the test server.
    record Guard(RegionManager manager) {
        public static Guard getInstance() { throw new UnsupportedOperationException(); }
        public Guard getPlatform() { return this; }
        public Guard getRegionContainer() { return this; }
        public RegionManager get(World world) { return manager; }
    }

    static class Adapter {
        public static World adapt(World world) { return world; }
    }

    record Position(int x, int y, int z) {
        public static Position at(int x, int y, int z) { return new Position(x, y, z); }
    }

    interface RegionManager {
        Region getRegion(String id);
        List<String> getApplicableRegionsIDs(Position position);
    }

    enum State { ALLOW, DENY }
    record Flag(String getName) {}
    record Region(Map<Flag, State> getFlags, boolean hasMembersOrOwners) {}
}
