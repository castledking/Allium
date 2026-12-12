package codes.castled.allium.item;

import codes.castled.allium.text.TextFormatter;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AnvilColorListenerTest {
    @Test
    void permitsIndividualCodesWithoutInheritingChatOrOtherAnvilFormatting() {
        var permissions = Set.of("allium.anvil.color.red", "allium.anvil.format.italic", "allium.chat.color");
        String parsed = AnvilColorListener.filter("&aA &c&l&oB &#00FF00C <#FCD05C>D</#FCD05C>", permissions::contains);
        assertEquals("A &c&oB C D", parsed);
        assertEquals("A §c§oB C D", TextFormatter.toLegacy(parsed));
    }

    @Test
    void handlesMixedHexAndMiniMessageWithSeparatePermissions() {
        var permissions = Set.of("allium.anvil.color.hex", "allium.anvil.minimessage", "allium.anvil.minimessage.color");
        String parsed = AnvilColorListener.filter("&x&0&0&F&F&0&0A <c:#FCD05C>B</c> <rainbow>C</rainbow>", permissions::contains);
        assertEquals("&x&0&0&F&F&0&0A <c:#FCD05C>B</c> C", parsed);
        assertEquals("A B C", TextFormatter.parse(parsed).toPlainText());
    }
}
