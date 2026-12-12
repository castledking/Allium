package codes.castled.allium.sign;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DynamicSignTest {
    @Test
    void fourLongTemplatesAndSettingsRoundTripOnTheSign() {
        DynamicSign sign = DynamicSign.create();
        String line = "&6Balance for %player_name%: %vault_eco_balance_formatted% | ⭐";
        sign = DynamicSigns.edited(sign, "line", ("line 3 " + line).split(" "), true);
        sign = DynamicSigns.edited(sign, "range", new String[]{"range", "64"}, true);
        sign = DynamicSigns.edited(sign, "interval", new String[]{"interval", "7"}, true);
        sign = DynamicSigns.edited(sign, "mode", new String[]{"mode", "shared"}, true);

        assertEquals(line, sign.lines().get(2));
        assertEquals(64, sign.range());
        assertEquals(7, sign.interval());
        assertFalse(sign.individual());
        assertEquals(sign, DynamicSign.decode(sign.encode()));
        assertNull(DynamicSign.decode(sign.encode() + "|extra"));
        assertEquals("", DynamicSigns.edited(sign, "line", new String[]{"line", "3"}, false).lines().get(2));
    }

    @Test
    void templatePermissionAndLimitsApplyToEveryEditorEntryPoint() {
        DynamicSign sign = DynamicSign.create();
        assertThrows(IllegalArgumentException.class, () -> DynamicSigns.edited(sign, "line",
                new String[]{"line", "1", "%vault_eco_balance%"}, false));
        assertThrows(IllegalArgumentException.class, () -> DynamicSigns.edited(sign, "line",
                new String[]{"line", "5", "Plain"}, true));
        assertThrows(IllegalArgumentException.class, () -> DynamicSigns.edited(sign, "line",
                new String[]{"line", "1", "x".repeat(DynamicSign.MAX_LINE + 1)}, true));
        assertThrows(IllegalArgumentException.class, () -> DynamicSigns.edited(sign, "interval",
                new String[]{"interval", "0"}, true));
        assertThrows(IllegalArgumentException.class, () -> DynamicSigns.edited(sign, "range",
                new String[]{"range", "65"}, true));
        assertThrows(IllegalArgumentException.class, () -> DynamicSigns.edited(sign, "mode",
                new String[]{"mode", "invalid"}, true));
    }
}
