package codes.castled.allium.legacy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pre-1.16 has no hex colours: a hex code becomes the nearest legacy colour, never nothing. */
class LegacyHexColorTest {

    @Test
    void hexMapsToTheNearestLegacyColour() {
        assertEquals("\u00a79", LegacyCompat.nearestLegacyColor("5F2EC7"), "a blue-violet reads as blue, not as the format's gray");
        assertEquals("\u00a74", LegacyCompat.nearestLegacyColor("FF0000"), "pure red is closest to dark red");
        assertEquals("\u00a7f", LegacyCompat.nearestLegacyColor("FFFFFF"));
        assertEquals("\u00a7a", LegacyCompat.nearestLegacyColor("55FF55"), "an exact colour maps to itself");
        assertEquals("", LegacyCompat.nearestLegacyColor("not-hex"));
    }
}
