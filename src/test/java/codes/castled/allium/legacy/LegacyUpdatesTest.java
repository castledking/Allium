package codes.castled.allium.legacy;

import codes.castled.allium.portable.update.ReleaseNotes;
import codes.castled.allium.portable.update.UpdatePlatform;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.chat.ComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyUpdatesTest {

    @Test
    void clickAndHoverTagsBecomeChatJson() {
        String json = LegacyUpdates.json("&7[&dAllium&7] &dAllium 1.1.0 &7is out. "
                + "<click:run_command:/allium changelog new><hover:show_text:'&7See what\\'s new'>&b[What's new]</hover></click>"
                + " <click:open_url:https://github.com/castledking/Allium/releases/tag/v1.1.0>&a[Notes]</click> after");
        BaseComponent[] parts = ComponentSerializer.parse(json);
        assertEquals("[Allium] Allium 1.1.0 is out. [What's new] [Notes] after", TextComponent.toPlainText(parts).replaceAll("§.", ""));
        BaseComponent whatsNew = find(parts, "[What's new]");
        assertEquals(ClickEvent.Action.RUN_COMMAND, whatsNew.getClickEvent().getAction());
        assertEquals("/allium changelog new", whatsNew.getClickEvent().getValue());
        assertTrue(json.contains("See what's new"), json);
        BaseComponent notes = find(parts, "[Notes]");
        assertEquals(ClickEvent.Action.OPEN_URL, notes.getClickEvent().getAction());
        assertNull(find(parts, " after").getClickEvent(), "a closed click does not leak into later text");
        assertTrue(json.contains("\"text\":\"§a after\""), "the colour carries across a closing tag: " + json);
    }

    @Test
    void quotesEscapeForJson() {
        assertEquals("\"a\\\"b\\\\c\\n\\u0001\"", LegacyUpdates.quote("a\"b\\c\n\u0001"));
    }

    @Test
    void notesStayLiteralAndStyled() {
        List<ReleaseNotes.Block> blocks = ReleaseNotes.parse("## Legacy Bukkit\n- **New:** `/allium update` &cfor 1.12\n  - nested\n## Paper\n- paper only\n",
                UpdatePlatform.LEGACY);
        assertEquals(3, blocks.size(), "the Paper section is not shown on Legacy");
        assertEquals("§6§lLegacy Bukkit", LegacyUpdates.line(blocks.get(0)));
        String bullet = LegacyUpdates.line(blocks.get(1));
        assertTrue(bullet.startsWith("§8• §e§lNew:"), bullet);
        assertTrue(bullet.contains("§b/allium update") && bullet.contains("&cfor 1.12"), "release text keeps a literal &c: " + bullet);
        assertTrue(LegacyUpdates.line(blocks.get(2)).startsWith("  §8◦ "));
    }

    @Test
    void subtitlesAndAges() {
        assertEquals("Updates in game", LegacyUpdates.subtitle("Allium v1.1.0 — Updates in game"));
        assertEquals("", LegacyUpdates.subtitle("Allium v1.1.0"));
        assertEquals("just now", LegacyUpdates.ago(System.currentTimeMillis()));
        assertFalse(LegacyUpdates.ago(System.currentTimeMillis() - 3 * 86_400_000L).contains("h ago"));
    }

    private static BaseComponent find(BaseComponent[] parts, String text) {
        for (BaseComponent part : parts) {
            if (part instanceof TextComponent && TextComponent.toPlainText(part).replaceAll("§.", "").equals(text)) return part;
            if (part.getExtra() != null) {
                BaseComponent found = find(part.getExtra().toArray(new BaseComponent[0]), text);
                if (found != null) return found;
            }
        }
        return null;
    }
}
