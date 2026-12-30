package codes.castled.ServerManager.editor

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Base64

class EditorBrandingTest {
    @TempDir lateinit var root: File
    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aOxkAAAAASUVORK5CYII=")
    @Test fun `server icon comes from the root and missing or invalid icons fall back`() {
        val bytes = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aOxkAAAAASUVORK5CYII=")
        File(root, "server-icon.png").writeBytes(bytes)
        val brand = EditorBranding.load(root, "My Server", "server-icon.png")
        assertEquals("My Server", brand.name)
        assertEquals("data:image/png;base64," + Base64.getEncoder().encodeToString(bytes), brand.icon)
        assertEquals(EditorBranding(), EditorBranding.load(root, " ", "missing.png"))
        File(root, "bad.png").writeText("not really png")
        assertNull(EditorBranding.load(root, null, "bad.png").icon)
        assertNull(EditorBranding.load(root, null, "../server-icon.png").icon)
    }

    @Test fun `configured plugin icon folder takes priority over the same server-root path`() {
        val plugin = File(root, "plugins/ServerManager")
        val localBytes = png + byteArrayOf(0)
        File(plugin, "icon/logo.png").apply { parentFile.mkdirs(); writeBytes(localBytes) }
        File(root, "icon/logo.png").apply { parentFile.mkdirs(); writeBytes(png) }
        val brand = EditorBranding.load(root, "Custom", "icon/logo.png", plugin)
        assertEquals("data:image/png;base64," + Base64.getEncoder().encodeToString(localBytes), brand.icon)
        // The folder is chosen through the configured path, not fixed to icon/.
        File(plugin, "branding/alternate.png").apply { parentFile.mkdirs(); writeBytes(png) }
        assertNotNull(EditorBranding.load(root, "Custom", "branding/alternate.png", plugin).icon)
    }

    @Test fun `missing and invalid plugin-local copies retain the Minecraft root-icon fallback`() {
        val plugin = File(root, "plugins/ServerManager").apply { mkdirs() }
        File(root, "server-icon.png").writeBytes(png)
        val expected = "data:image/png;base64," + Base64.getEncoder().encodeToString(png)
        assertEquals(expected, EditorBranding.load(root, null, "server-icon.png", plugin).icon)
        File(plugin, "server-icon.png").writeText("not a PNG")
        assertEquals(expected, EditorBranding.load(root, null, "server-icon.png", plugin).icon)
        assertNull(EditorBranding.load(root, null, "", plugin).icon)
    }

    @Test fun `plugin-local icons cannot escape their root using traversal or links`() {
        val plugin = File(root, "plugins/ServerManager").apply { mkdirs() }
        File(root, "outside.png").writeBytes(png)
        assertNull(EditorBranding.load(root, null, "../../outside.png", plugin).icon)
        java.nio.file.Files.createSymbolicLink(File(plugin, "escape.png").toPath(), File(root, "outside.png").toPath())
        assertNull(EditorBranding.load(root, null, "escape.png", plugin).icon)
    }
}
