package codes.castled.allium.portable;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NativeRequestLandingTest {
    private final Homes.Position anchor = new Homes.Position("world", -0.1, 22.5, 4.5, 30, 0);

    private Homes.Position landing(NativeRequestLanding.Surface blocks) {
        return NativeRequestLanding.find(anchor, 0.6, 1.8, -64, 319, 0, 0, 100, blocks);
    }

    @Test void footprintIsCheckedAcrossColumnEdgesIncludingHeadroomAboveTheAnchor() {
        assertNull(landing((x, y, z, body) -> y == 22 ? 0.5 : y == 24 ? 1 : 0));
        assertNull(landing((x, y, z, body) -> y == 22 ? 0.5 : y == 23 ? Double.NaN : 0));
        assertNull(landing((x, y, z, body) -> y == 22 ? 1 : 0));
        assertNull(landing((x, y, z, body) -> y == 12 ? 1.5 : y == 11 ? 1 : 0));
        assertNull(landing((x, y, z, body) -> y == 12 ? body.support(x, z, .25, .25, .75, .75, 1) : y == 7 ? 1 : 0));
    }

    @Test void cliffAndSideHazardRecenterOnTheSameBlockAndWaterArrivesOnTheSurface() {
        var cliff = landing((x, y, z, body) -> x == -1 && y == 12 ? .5 : 0);
        assertEquals(-.5, cliff.x);
        assertEquals(12.5, cliff.y);
        var wall = landing((x, y, z, body) -> y == 12 ? 1 : x == 0 && y == 13 ? Double.NaN : 0);
        assertEquals(-.5, wall.x);
        assertEquals(13, wall.y);
        assertEquals(23, landing((x, y, z, body) -> y == 22 ? NativeRequestLanding.WATER : 0).y);
    }

    @Test void borderCheckPrecedesBlockReadsAndUsesTheTravellersWidth() {
        assertNull(NativeRequestLanding.find(anchor, 1.5, 3, -64, 319, 0, 0, 10,
                (x, y, z, body) -> fail("outside world border")));
    }

    @Test void firePortalsPowderSnowAndHotFloorsCannotSupportRequests() {
        for (String block : new String[]{"lava", "fire", "campfire", "powder_snow", "magma_block", "cactus",
                "pointed_dripstone", "end_portal", "nether_portal"}) {
            assertTrue(NativeRequestLanding.hazardous("minecraft:" + block));
        }
        assertFalse(NativeRequestLanding.hazardous("minecraft:grass_block"));
    }
}
