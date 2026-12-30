package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeWorth;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeWorthNamesTest {
    @Test
    void pricesUseRegistryKeysAndRepliesUseReadableNames(@TempDir Path folder) throws Exception {
        var platform = new TestPlatform(folder);
        var dispatcher = new CommandDispatcher<TestPlatform.Source>();
        platform.dispatcher = dispatcher;
        SuggestionProvider<TestPlatform.Source> empty = (ctx, builder) -> builder.buildFuture();
        NativeEconomyCommands.register(dispatcher, platform, new NativeEconomy.PendingConfirmations(), empty, empty);
        var player = platform.join("Alex", true);
        var source = player.source();

        assertEquals(1, dispatcher.execute("setworth 3.50 iron_ingot", source));
        assertEquals(new BigDecimal("3.50"), new NativeWorth(folder).priceOf("minecraft:iron_ingot"));
        assertTrue(player.text().get(0).contains("Set the worth of Iron Ingot"));
        assertEquals(1, dispatcher.execute("worth iron_ingot", source));
        assertTrue(player.text().get(1).contains("Iron Ingot is worth"));

        player.heldId = "minecraft:iron_ingot";
        player.heldName = "Iron Ingot";
        player.customName = "§cmy_Coin";
        player.heldCount = 2;
        assertEquals(1, dispatcher.execute("worth", source));
        assertTrue(player.lines.get(2).plain().contains("§f2 my_Coin"));
        assertEquals(1, dispatcher.execute("sell hand", source));
        assertTrue(player.text().get(3).contains("Sold 2 my_Coin for"));
        assertEquals(0, player.heldCount);
    }
}
