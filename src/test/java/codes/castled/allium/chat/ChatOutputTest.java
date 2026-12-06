package codes.castled.allium.chat;
import codes.castled.allium.messaging.UntrustedText;
import codes.castled.allium.text.*;
import com.google.gson.JsonParser;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class ChatOutputTest {
    private static void collect(net.md_5.bungee.api.chat.BaseComponent node,List<net.md_5.bungee.api.chat.BaseComponent> out){out.add(node);if(node.getExtra()!=null)for(var child:node.getExtra())collect(child,out);}
    @Test void bodyCannotInjectTemplatePlaceholdersOrInteractiveTags(){var viewer=mock(Player.class);var body=UntrustedText.parse("{name} <click:run_command:'/op me'>https://x.test</click>",UntrustedText.Allow.NONE);String json=ChatOutput.render("&a{name}&f: {message}",Map.of("name",UntrustedText.parse("Alice",UntrustedText.Allow.NONE),"message",body),viewer,"id","Alice","default",new YamlConfiguration());assertTrue(json.contains("{name}"));assertFalse(json.contains("clickEvent"));assertFalse(json.contains("hoverEvent"));assertTrue(json.contains("run_command"));}
    @Test void onlyStaffNameGetsDeletionControls(){var viewer=mock(Player.class);when(viewer.hasPermission("allium.delmsg")).thenReturn(true);var c=new YamlConfiguration();c.set("chat-hover.delete-hover-mode","name");String json=ChatOutput.render("{name}: {message}",Map.of("name",UntrustedText.parse("Alice",UntrustedText.Allow.NONE),"message",UntrustedText.parse("BODY",UntrustedText.Allow.NONE)),viewer,"session:4","Alice","default",c);assertTrue(json.contains("/delmsg session:4"));var nodes=net.md_5.bungee.chat.ComponentSerializer.parse(json);var all=new ArrayList<net.md_5.bungee.api.chat.BaseComponent>();for(var node:nodes)collect(node,all);var body=all.stream().filter(n->n.toPlainText().equals("BODY")).findFirst().orElseThrow();assertNull(body.getClickEvent());assertNull(body.getHoverEvent());}
    @Test void staffLinesStartWithADeleteButtonThatDeletesAtOnce(){
        var staff=mock(Player.class);when(staff.hasPermission("allium.delmsg")).thenReturn(true);var regular=mock(Player.class);
        var values=Map.of("name",UntrustedText.parse("Alice",UntrustedText.Allow.NONE),"message",UntrustedText.parse("hi",UntrustedText.Allow.NONE));
        var config=new YamlConfiguration();
        String staffJson=ChatOutput.render("{name}: {message}",values,staff,"session:9","Alice","default",config);
        String regularJson=ChatOutput.render("{name}: {message}",values,regular,"session:9","Alice","default",config);
        var nodes=net.md_5.bungee.chat.ComponentSerializer.parse(staffJson);
        assertEquals("[X] Alice: hi",BaseComponent.toPlainText(nodes));
        var all=new ArrayList<BaseComponent>();for(var node:nodes)collect(node,all);
        var button=all.stream().filter(n->n instanceof TextComponent t&&t.getText().equals("[X] ")).findFirst().orElseThrow();
        assertEquals(net.md_5.bungee.api.chat.ClickEvent.Action.RUN_COMMAND,button.getClickEvent().getAction());
        assertEquals("/delmsg session:9",button.getClickEvent().getValue());
        assertTrue(staffJson.contains("Click to delete this message"));
        assertEquals("Alice: hi",BaseComponent.toPlainText(net.md_5.bungee.chat.ComponentSerializer.parse(regularJson)));
        assertFalse(regularJson.contains("run_command"));
        config.set("chat-hover.delete-button.text","");
        assertEquals("Alice: hi",BaseComponent.toPlainText(net.md_5.bungee.chat.ComponentSerializer.parse(ChatOutput.render("{name}: {message}",values,staff,"session:9","Alice","default",config))));
        config.set("chat-hover.delete-button.text","&4\u2716 ");config.set("chat-hover.delete-button.hover","&7Remove");
        String custom=ChatOutput.render("{name}: {message}",values,staff,"session:9","Alice","default",config);
        assertTrue(BaseComponent.toPlainText(net.md_5.bungee.chat.ComponentSerializer.parse(custom)).startsWith("\u2716 "));assertTrue(custom.contains("Remove"));
    }
    @Test void blankEntriesAreDistinctPacketsNotNewlineBatches(){var out=new HashSet<String>();for(int i=0;i<500;i++){String json=ChatOutput.blank(i);assertFalse(json.contains("\\n"));assertTrue(out.add(json));}assertEquals(500,out.size());}
    @Test void staffPrefixRetainsConfiguredHoverAboveDeletionFooter() {
        var staff = mock(Player.class);
        when(staff.hasPermission("allium.delmsg")).thenReturn(true);
        var regular = mock(Player.class);
        var config = new YamlConfiguration();
        config.set("chat-hover.groups.default.prefix.hover", List.of("&7{player}", "&6First Joined"));
        config.set("chat-hover.groups.default.prefix.action", "run-command");
        config.set("chat-hover.groups.default.prefix.click", "/help");
        var values = Map.of("prefix", TextFormatter.parse("&c[Owner]"), "name", TextFormatter.parse("Alice"));
        String staffJson = ChatOutput.render("{prefix}{name}", values, staff, "session:4", "Alice", "owner", config);
        String regularJson = ChatOutput.render("{prefix}{name}", values, regular, "session:4", "Alice", "owner", config);
        assertTrue(staffJson.contains("First Joined"), staffJson);
        // The last match is the footer; the first is the delete button in front of the line.
        assertTrue(staffJson.indexOf("First Joined") < staffJson.lastIndexOf("Click to delete this message"), staffJson);
        assertTrue(staffJson.contains("/delmsg session:4"));
        assertTrue(regularJson.contains("First Joined"));
        assertTrue(regularJson.contains("/help"));
        assertFalse(regularJson.contains("/delmsg"));
    }

    @Test void hoverTextDoesNotInheritTheFrameOrIconFont() {
        var config = new YamlConfiguration();
        config.set("chat-hover.groups.default.name.hover", List.of("[frame:red]", "<glyph:coin>&6Balance"));
        config.set("chat-hover.delete-button.text", ""); // hoverFonts reads the first node's hover: the name
        var hooks = new ChatOutput.Hooks(text -> text, id -> glyph("\ue001", "nexo:default"), (frame, lines) -> {
            assertEquals("red", frame);
            var rendered = new ArrayList<BaseComponent>();
            rendered.add(glyph("\ue002", "curios:frames"));
            for (var line : lines) {
                rendered.add(new TextComponent("\n"));
                rendered.addAll(Arrays.asList(line));
            }
            return rendered.toArray(BaseComponent[]::new);
        });
        var audience = ChatOutput.prepare("{name}", Map.of("name", TextFormatter.parse("Alice")),
                "session:4", "Alice", "default", config, hooks);
        var withoutFrame = ChatOutput.prepare("{name}", Map.of("name", TextFormatter.parse("Alice")),
                "session:4", "Alice", "default", config, new ChatOutput.Hooks(hooks.expand(), hooks.glyph(),
                        (frame, lines) -> null));

        for (String json : List.of(audience.ordinary(), audience.staff())) {
            var fonts = hoverFonts(json);
            assertEquals(Key.key("curios:frames"), fonts.get("\ue002"));
            assertEquals(Key.key("nexo:default"), fonts.get("\ue001"));
            assertEquals(Key.key("minecraft:default"), fonts.get("Balance"));
        }
        assertEquals(Key.key("minecraft:default"), hoverFonts(audience.staff()).get("Click to delete this message"));
        var unframedFonts = hoverFonts(withoutFrame.ordinary());
        assertEquals(Key.key("nexo:default"), unframedFonts.get("\ue001"));
        assertEquals(Key.key("minecraft:default"), unframedFonts.get("Balance"));
    }

    private static BaseComponent glyph(String text, String font) {
        var component = new TextComponent(text);
        component.setFont(font);
        return component;
    }

    private static Map<String, Key> hoverFonts(String json) {
        var hover = JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("extra").get(0)
                .getAsJsonObject().getAsJsonObject("hoverEvent");
        // Decode the hover payload as one component, including style inheritance between array entries.
        var tooltip = GsonComponentSerializer.gson().deserializeFromTree(
                hover.has("contents") ? hover.get("contents") : hover.get("value"));
        var fonts = new HashMap<String, Key>();
        collectFonts(tooltip, Key.key("minecraft:default"), fonts);
        return fonts;
    }

    private static void collectFonts(Component node, Key inherited, Map<String, Key> fonts) {
        Key font = node.font() == null ? inherited : node.font();
        if (node instanceof net.kyori.adventure.text.TextComponent text) fonts.put(text.content(), font);
        for (Component child : node.children()) collectFonts(child, font, fonts);
    }

    @Test void gradientPlusWhiteMeansUnsetAndRealEndpointsAreRetained(){assertTrue(ChatDecorations.palette("&fAlice").isEmpty());assertTrue(ChatDecorations.palette("%gradient_displayname%").isEmpty());assertEquals(List.of(0xff0000,0x00ff00),ChatDecorations.palette("&#ff0000A&#00ff00B"));}
    @Test void solidCustomGradientColorUsesTheLegacyNamedStop() {
        assertEquals(List.of(0xf25657, 0xff5555), ChatDecorations.palette("&#f25657A&#f25657lice"));
        assertEquals(List.of(0xff5555, 0xff5555), ChatDecorations.palette("&cAlice"));
    }
    @Test void channelSettingsRejectAmbiguousAliasesAndBadRadius(){var c=new YamlConfiguration();c.set("chat.channels.list.alpha.aliases",List.of("same"));c.set("chat.channels.list.beta.aliases",List.of("same"));final var ambiguous=c;assertThrows(IllegalArgumentException.class,()->ChatSettings.read(ambiguous));c=new YamlConfiguration();c.set("chat.channels.local-channel.radius",Double.NaN);final var bad=c;assertThrows(IllegalArgumentException.class,()->ChatSettings.read(bad));}
}
