package codes.castled.ServerManager.editor

import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class InGameDocumentTest {
    @Test fun `discarding list edits keeps earlier unsaved edits and preserves typed entries`() {
        val doc = InGameDocument.parse("config.yml", "flag: false\nrewards: [1, true, 'two']\n")
        doc.setScalar("flag", "true")
        doc.openList("rewards")
        doc.clearList("rewards")
        assertTrue(doc.listChanged)
        doc.closeList(discard = true)
        assertEquals(listOf(1, true, "two"), doc.list("rewards"))
        assertEquals(true, doc.value("flag"))
        assertTrue(doc.dirty)
        assertNull(doc.listPath)
    }

    @Test fun `save and continue resets the list discard point to the latest saved list`() {
        val doc = InGameDocument.parse("config.yml", "messages: [first]\n")
        doc.openList("messages")
        doc.addList("messages", "second")
        doc.saved(doc.serialize())
        assertFalse(doc.listChanged)
        doc.editList("messages", 0, "modified")
        doc.closeList(discard = true)
        assertEquals(listOf("first", "second"), doc.list("messages"))
        assertFalse(doc.dirty)
        doc.openList("messages")
        doc.removeList("messages", 0)
        doc.closeList()
        assertEquals(listOf("second"), doc.list("messages"))
        assertTrue(doc.dirty)
    }

    @Test fun `held item is copied without consuming it and cannot overwrite scalar keys`() {
        val doc = InGameDocument.parse("config.yml", "amount: 12\n")
        val item = ItemStack(Material.DIAMOND, 3)
        assertThrows(IllegalArgumentException::class.java) { doc.setItem("amount", item) }
        assertThrows(IllegalArgumentException::class.java) { doc.setItem("amount", item, replace = true) }
        assertThrows(IllegalArgumentException::class.java) { doc.setItem("prize", ItemStack(Material.AIR)) }
        assertFalse(doc.dirty)
        doc.setItem("prize", item)
        assertEquals(3, item.amount)
        item.amount = 2
        assertEquals(3, (doc.value("prize") as ItemStack).amount)
        assertThrows(IllegalArgumentException::class.java) { doc.setItem("prize", item) }
        assertThrows(IllegalStateException::class.java) { doc.setScalar("prize", "oops") }
        doc.setItem("prize", item, replace = true)
        assertEquals(2, (doc.value("prize") as ItemStack).amount)
        assertTrue(doc.dirty)
    }

    @Test fun `root and nested YAML lists can be edited without changing other value types`() {
        val doc = InGameDocument.parse("config.yml", """
            # Keep this config comment
            messages:
              welcome:
                - 'one'
                - 'two'
            mixed:
              - 42
              - true
              - '001'
              - nested: keep
            enabled: true
        """.trimIndent())
        doc.editList("messages.welcome", 1, "new message: with colon")
        doc.addList("messages.welcome", "third")
        doc.removeList("messages.welcome", 0)
        doc.editList("mixed", 0, "84")
        doc.editList("mixed", 1, "false")
        doc.editList("mixed", 2, "002")
        val reopened = InGameDocument.parse("config.yml", doc.serialize())
        assertEquals(listOf("new message: with colon", "third"), reopened.list("messages.welcome"))
        assertEquals(listOf(84, false, "002", mapOf("nested" to "keep")), reopened.list("mixed"))
        assertEquals(true, reopened.value("enabled"))
        assertTrue(doc.serialize().contains("Keep this config comment"))
    }
    @Test fun `list deletion and clearing affect only the selected list`() {
        val doc = InGameDocument.parse("config.yml", "first: [a, b]\nnested:\n  second: [x, y]\n")
        doc.clearList("nested.second")
        assertEquals(listOf("a", "b"), doc.list("first"))
        assertTrue(doc.list("nested.second").isEmpty())
        doc.delete("nested.second")
        assertNull(doc.value("nested.second"))
    }
    @Test fun `invalid typed input leaves the old value intact`() {
        val doc = InGameDocument.parse("config.yml", "amount: 12\nenabled: true\nvalues: [7, true]\n")
        assertThrows(NumberFormatException::class.java) { doc.setScalar("amount", "word") }
        assertThrows(IllegalArgumentException::class.java) { doc.editList("values", 1, "maybe") }
        assertEquals(12, doc.value("amount"))
        assertEquals(listOf(7, true), doc.list("values"))
        assertFalse(doc.dirty)
    }
    @Test fun `sections and new lists survive saving and reopening`() {
        val doc = InGameDocument.parse("config.yml", "existing: keep\n")
        doc.create("rewards", "section")
        doc.create("rewards.commands", "list")
        doc.addList("rewards.commands", "'say hello: world'")
        doc.create("rewards.amount", "value", "3")
        val reopened = InGameDocument.parse("config.yml", doc.serialize())
        assertEquals(listOf("say hello: world"), reopened.list("rewards.commands"))
        assertEquals(3, reopened.value("rewards.amount"))
    }
    @Test fun `plain text and properties edit as lines and retain final newline`() {
        val doc = InGameDocument.parse("server.properties", "motd=old\nmax-players=10\n")
        doc.setLine(0, "motd=new")
        doc.addLine("online-mode=true")
        assertEquals("motd=new\nmax-players=10\nonline-mode=true\n", doc.serialize())
        val snapshot = doc.serialize()
        doc.setLine(0, "motd=newer")
        doc.saved(snapshot)
        assertTrue(doc.dirty, "acknowledging old content cannot clear a newer edit")
    }
}
