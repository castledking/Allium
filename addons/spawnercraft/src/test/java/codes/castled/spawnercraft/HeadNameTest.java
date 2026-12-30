package codes.castled.spawnercraft;

import com.google.gson.JsonParser;
import org.bukkit.inventory.meta.SkullMeta;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HeadNameTest {
    // The Spigot API used by the test suite has no component setter.
    abstract static class JsonMeta implements SkullMeta {
        private String displayName;

        @Override public abstract SkullMeta clone();
    }

    @Test
    void spigotNamesExplicitlyDisableInheritedItalics() {
        var skull = mock(JsonMeta.class);
        for (String name : new String[]{"Zombie Head", "Warm Cow Head", "Wither Skeleton Skull"}) {
            Heads.setHeadName(skull, name);
            var json = JsonParser.parseString(skull.displayName).getAsJsonObject();
            assertEquals(name, json.get("text").getAsString());
            assertFalse(json.get("italic").getAsBoolean());
        }
    }

    @Test
    void unknownMetadataStillGetsTheCatalogueName() {
        var skull = mock(SkullMeta.class);
        Heads.setHeadName(skull, "Warm Cow Head");
        verify(skull).setDisplayName("Warm Cow Head");
    }
}
