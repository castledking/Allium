package codes.castled.allium.command.essentials;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.message.MessageManager;
import codes.castled.allium.message.Messages;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.entity.Player;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class EditSignCommandTest {
    private final PluginStart plugin = mock(PluginStart.class);
    private final MessageManager messages = mock(MessageManager.class);
    private final PluginManager manager = mock(PluginManager.class);
    private final Player player = mock(Player.class);
    private final Sign sign = mock(Sign.class);
    private final SignSide face = mock(SignSide.class);
    private final EditSignCommand command = new EditSignCommand(plugin);
    private final String[] text = {"A", "§bB", "C", "D"};

    @BeforeEach void setup() {
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getName()).thenReturn("Allium");
        when(plugin.getMessageManager()).thenReturn(messages);
        when(server.getPluginManager()).thenReturn(manager);
        Block block = mock(Block.class);
        when(player.getTargetBlockExact(6)).thenReturn(block);
        when(player.getEyeLocation()).thenReturn(new Location(null, 0, 2, 3));
        when(block.getState()).thenReturn(sign);
        when(sign.getLocation()).thenReturn(new Location(null, 0, 0, 0));
        when(sign.getSide(Side.FRONT)).thenReturn(face);
        var pdc = mock(PersistentDataContainer.class);
        when(sign.getPersistentDataContainer()).thenReturn(pdc);
        when(face.getLines()).thenReturn(text);
        when(sign.isEditable()).thenReturn(true);
        when(sign.update(false, false)).thenReturn(true);
    }

    private void run(String... args) {
        command.execute(new BukkitCommandContext(plugin, command.spec(), player, "sign", args));
    }

    @Test void copyLineDefaultsToOriginalRowAndCanAlsoTargetAnotherRow() {
        run("copy", "2");
        verify(messages).send(player, Messages.EDIT_SIGN_COPIED);
        verify(manager, never()).callEvent(any());
        text[1] = "replacement";
        run("paste");
        run("paste", "4");
        verify(face).setLine(1, "§bB");
        verify(face).setLine(3, "§bB");
        verify(face, times(2)).setLine(anyInt(), anyString());
    }

    @Test void fullCopySupportsSingleRowAndWholeFacePasteIncludingBlankRows() {
        text[2] = "";
        run("copy");
        text[0] = "new";
        text[2] = "erase";
        run("paste", "3");
        verify(face).setLine(2, "");
        verify(face, never()).setLine(eq(0), anyString());
        run("paste");
        verify(face).setLine(0, "A");
        verify(face, times(2)).setLine(2, "");
    }

    @Test void lockedSignRejectsLinePasteBeforeSendingChangeEvent() {
        run("copy", "1");
        when(sign.isEditable()).thenReturn(false);
        run("paste", "2");
        verify(messages).send(player, Messages.EDIT_SIGN_LOCKED);
        verify(manager, never()).callEvent(any());
    }

    @Test void invalidRowsDoNotReplaceTheClipboardAndCancelledPastesDoNotWrite() {
        run("copy", "1");
        run("copy", "5");
        run("paste", "0");
        verify(messages).send(player, Messages.NUMBER_INVALID, "{input}", "5");
        verify(messages).send(player, Messages.NUMBER_INVALID, "{input}", "0");
        doAnswer(call -> {
            SignChangeEvent event = call.getArgument(0);
            assertEquals("A", event.getLine(3));
            event.setCancelled(true);
            return null;
        }).when(manager).callEvent(any(SignChangeEvent.class));
        run("paste", "4");
        verify(manager).callEvent(any(SignChangeEvent.class));
        verify(sign, never()).update(anyBoolean(), anyBoolean());
    }
}
