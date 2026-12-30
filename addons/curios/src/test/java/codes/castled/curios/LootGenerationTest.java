package codes.castled.curios;

import org.bukkit.event.world.LootGenerateEvent;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class LootGenerationTest {
    @Test
    void absentTableLeavesGeneratedItemsAlone() {
        var plugin = mock(CuriosPlugin.class, CALLS_REAL_METHODS);
        var event = mock(LootGenerateEvent.class);

        plugin.loot(event);

        verify(event).getLootTable();
        verifyNoMoreInteractions(event);
    }
}
