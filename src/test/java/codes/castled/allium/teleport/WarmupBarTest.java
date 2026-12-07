package codes.castled.allium.teleport;

import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code teleport.warmup-bar}: reading it, its text and how full it is. */
class WarmupBarTest {

    private final List<String> warnings = new ArrayList<>();

    @Test
    void theShippedConfigHasTheBarOffWithItsDefaultLook() throws Exception {
        YamlConfiguration shipped = new YamlConfiguration();
        try (var in = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            shipped.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        WarmupBar bar = WarmupBar.read(shipped, warnings::add);
        assertFalse(bar.enabled(), "opt-in, like the AFK action bar");
        assertEquals(BarColor.YELLOW, bar.color());
        assertEquals(BarStyle.SOLID, bar.style());
        assertFalse(bar.fill());
        assertTrue(warnings.isEmpty(), warnings.toString());
        assertEquals(WarmupBar.NONE, WarmupBar.read(new YamlConfiguration(), warnings::add), "no section, no bar");
    }

    @Test
    void readsColourStyleAndFillAsWrittenInTheConfig() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("teleport.warmup-bar.text", "&eTeleporting in &f{time}s");
        config.set("teleport.warmup-bar.color", "Purple");
        config.set("teleport.warmup-bar.style", "segmented-10");
        config.set("teleport.warmup-bar.progress", "FILL");
        WarmupBar bar = WarmupBar.read(config, warnings::add);
        assertTrue(bar.enabled());
        assertEquals(BarColor.PURPLE, bar.color());
        assertEquals(BarStyle.SEGMENTED_10, bar.style());
        assertTrue(bar.fill());
        assertEquals("&eTeleporting in &f3s", bar.text(3));
        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    void anUnknownValueIsReportedAndFallsBackToTheDefault() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("teleport.warmup-bar.text", "Going in {warmup}");
        config.set("teleport.warmup-bar.color", "orange");
        config.set("teleport.warmup-bar.style", "segmented-7");
        config.set("teleport.warmup-bar.progress", "up");
        WarmupBar bar = WarmupBar.read(config, warnings::add);
        assertEquals(BarColor.YELLOW, bar.color());
        assertEquals(BarStyle.SOLID, bar.style());
        assertFalse(bar.fill());
        assertEquals("Going in 2", bar.text(2), "{warmup} works as in the language file");
        assertEquals(3, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("teleport.warmup-bar.color 'orange' is not one of pink, blue, red, green, yellow, purple, white"), warnings.get(0));
        assertTrue(warnings.get(1).contains("segmented-6, segmented-10, segmented-12, segmented-20; using solid"), warnings.get(1));
        assertTrue(warnings.get(2).contains("progress must be drain or fill"), warnings.get(2));
    }

    @Test
    void drainEmptiesAndFillFillsAsTheTimeRunsOut() {
        WarmupBar drain = new WarmupBar("x", BarColor.RED, BarStyle.SOLID, false);
        WarmupBar fill = new WarmupBar("x", BarColor.RED, BarStyle.SOLID, true);
        assertEquals(1.0, drain.progress(3000, 3000));
        assertEquals(0.25, drain.progress(750, 3000));
        assertEquals(0.0, drain.progress(-40, 3000), "never below empty once due");
        assertEquals(1.0, drain.progress(5000, 3000), "never above full");
        assertEquals(0.0, fill.progress(3000, 3000));
        assertEquals(0.75, fill.progress(750, 3000));
        assertEquals(1.0, fill.progress(-40, 3000));
    }
}
