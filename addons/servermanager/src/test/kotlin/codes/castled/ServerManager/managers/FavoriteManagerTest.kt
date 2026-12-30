package codes.castled.ServerManager.managers

import codes.castled.ServerManager.ServerManager
import org.bukkit.configuration.file.YamlConfiguration
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.*
import java.io.File
import java.util.UUID
import java.util.logging.Logger

class FavoriteManagerTest {
    @TempDir lateinit var root: File
    private val plugin = mock(ServerManager::class.java)
    private val log = mock(Logger::class.java)
    private val first = UUID.randomUUID()
    private val other = UUID.randomUUID()
    private val data get() = File(root, "favorites.yml")

    @BeforeEach fun prepare() {
        `when`(plugin.dataFolder).thenReturn(root)
        `when`(plugin.logger).thenReturn(log)
        data.writeText("""
            favorites:
              ordinary:
                file: example.yml
                key: test.setting
            $other:
              - second.yml
        """.trimIndent())
    }

    @Test fun noImplicitAccess() {
        val initial = data.readBytes()
        val m = FavoriteManager(plugin)
        assertTrue(m.getFavorites(first).isEmpty())
        assertEquals(listOf("second.yml"), m.getFavorites(other))
        assertArrayEquals(initial, data.readBytes())
        verify(log, never()).warning(contains("Invalid UUID"))
    }

    @Test fun clearSurvivesRestart() {
        val m = FavoriteManager(plugin)
        m.addFavorite(first, "first.yml")
        assertEquals(listOf("first.yml"), FavoriteManager(plugin).getFavorites(first))
        m.clearFavorites(first)
        assertTrue(FavoriteManager(plugin).getFavorites(first).isEmpty())
        m.reload()
        assertTrue(m.getFavorites(first).isEmpty())
    }

    @Test fun preserveLegacyOnWrite() {
        val m = FavoriteManager(plugin)
        m.addFavorite(first, "first.yml")
        m.clearFavorites(first)
        val saved = YamlConfiguration.loadConfiguration(data)
        assertEquals("example.yml", saved.getString("favorites.ordinary.file"))
        assertEquals("test.setting", saved.getString("favorites.ordinary.key"))
        assertEquals(listOf("second.yml"), saved.getStringList(other.toString()))
    }

    @Test fun malformedStillDiagnosed() {
        data.writeText("favorites:\n  bad:\n    file: x.yml\n")
        FavoriteManager(plugin)
        verify(log, atLeastOnce()).warning(anyString())
    }
}
