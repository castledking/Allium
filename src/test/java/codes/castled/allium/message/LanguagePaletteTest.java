package codes.castled.allium.message;

import codes.castled.allium.PluginStart;
import codes.castled.allium.config.ResourceSyncManager;
import codes.castled.allium.util.AlliumLogger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class LanguagePaletteTest {
    @TempDir Path folder;

    @Test void upgradedLocaleThemesStockLinesAndPreservesEditsSoundsAndValuePlaceholders() throws Exception {
        Path lang = Files.createDirectory(folder.resolve("lang")).resolve("en_US.yml");
        Files.writeString(lang, """
                # Operator's comment
                prefix: '&7[&dAllium&7]'
                core:
                  reload-success:
                    - '{prefix} &aConfiguration reloaded.'
                    - '[sound] minecraft:block.note_block.chime 1.1'
                  reload-failed:
                    - '{prefix} &cCustom failure message.'
                  test-bar:
                    - '[actionbar] {warning}Wait {time}'
                """);
        var plugin = mock(PluginStart.class);
        when(plugin.getDataFolder()).thenReturn(folder.toFile());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.logger()).thenReturn(mock(AlliumLogger.class));
        when(plugin.getResource(anyString())).thenAnswer(call -> getClass().getClassLoader().getResourceAsStream(call.getArgument(0)));
        var language = new LanguageManager(plugin, new ResourceSyncManager(plugin));
        language.load();

        var installed = YamlConfiguration.loadConfiguration(lang.toFile());
        assertEquals("colors", installed.getKeys(false).iterator().next());
        installed.set("colors.success", "&#FCD05C");
        installed.set("colors.warning", "<#A0B1C2>");
        installed.set("colors.accent", "&9");
        installed.set("colors.error", "&4");
        installed.save(lang.toFile());
        language.reload();

        assertEquals("&7[&9Allium&7]", language.get(Messages.PREFIX));
        assertEquals("{prefix} &#FCD05CConfiguration reloaded.", language.get("core.reload-success", null));
        assertEquals("{prefix} &cCustom failure message.", language.get("core.reload-failed", null));
        assertEquals("&#A0B1C2Wait {time}", language.getActionBar("core.test-bar"));
        assertEquals(1.1, language.getSound("core.reload-success").pitch());
        assertEquals("{prefix} &4Could not write the dump (&f{error}&4). The console has more.", language.get(Messages.DUMP_FAILED));
    }

    @Test void namedColorsAreSingleTokensAndInvalidOverridesInherit() {
        var parent = LanguagePalette.DEFAULT.withOverrides(name -> name.equals("error") ? "&4" : null);
        var child = parent.withOverrides(name -> name.equals("error") ? "&a &b" : name.equals("accent") ? "&1" : null);
        assertEquals("&4&1{error}{unknown}", child.apply("core.dump.failed", "{color:error}{accent}{error}{unknown}"));
    }
}
