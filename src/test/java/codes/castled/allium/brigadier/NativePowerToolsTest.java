package codes.castled.allium.brigadier;

import codes.castled.allium.tool.powertool.PowerToolCodec;
import codes.castled.allium.tool.powertool.PowerToolParameters;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativePowerToolsTest {
    @TempDir Path folder;

    static class Stack implements NativePlatform.ToolStack {
        String data, id = "minecraft:stick";
        int count = 1;
        public String itemId() { return id; }
        public int count() { return count; }
        public String binding() { return data; }
        public void bind(String data) { this.data = data; }
        public void consume() { count--; }
    }

    @Test void ptOwnsTheShortAliasAndKeepsBindingsAcrossReloads() throws Exception {
        TestPlatform p = spy(new TestPlatform(folder));
        var dispatcher = new CommandDispatcher<TestPlatform.Source>();
        var staff = p.join("Staff", true);
        var player = p.join("Alex", false);
        var stack = new Stack();
        when(p.heldTool(staff)).thenReturn(stack);
        when(p.installPowerTools(any())).thenReturn(true);
        NativeCommands.register(dispatcher, p);
        NativePowerToolCommands.register(dispatcher, p, (ctx,b) -> b.buildFuture());
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("pt /pong", player.source()));
        assertEquals(1, dispatcher.execute("pt /pong", staff.source()));
        assertEquals(1, dispatcher.execute("powertool add --t shift-right msg Hi {player}", staff.source()));
        assertEquals(1, dispatcher.execute("tool save ping_wand", staff.source()));
        assertEquals(1, dispatcher.execute("allium:pt clear", staff.source()));
        assertNull(stack.data);
        assertEquals(1, dispatcher.execute("pt bind ping_wand", staff.source()));
        var store = new NativePowerToolStore(folder);
        var tools = new NativePowerTools<>(p, store, null, System::currentTimeMillis);
        assertTrue(tools.interact(player.source(), player, stack, "right", false, false, null, null));
        assertEquals(List.of("Alex: /pong"), p.sudoed);
        assertTrue(tools.interact(player.source(), player, stack, "right", false, true, null, null));
        assertTrue(player.text().contains("Hi Alex"));
        assertEquals(1, dispatcher.execute("pt disable ping_wand", staff.source()));
        store.reload();
        assertNull(store.read(stack));
        assertEquals(1, dispatcher.execute("pt enable ping_wand", staff.source()));
        store.reload();
        assertNotNull(store.read(stack));
    }

    @Test void editsAndClicksEnforceCooldownsUsesAndSignedStackIdentity() throws Exception {
        var p = new TestPlatform(folder);
        var member = p.join("Alex", false);
        var clock = new AtomicLong(10000);
        var store = new NativePowerToolStore(folder);
        var tools = new NativePowerTools<>(p, store, null, clock::get);
        var args = new PowerToolCodec.DecodedInline(PowerToolParameters.EMPTY, null);
        for (String line : List.of("/pong", "cooldown 1s", "uses 2 --consume true"))
            args = NativePowerToolEditor.edit(args, line.split(" "));
        var stack = new Stack();
        String signed = store.encode(stack.id, NativePowerToolStore.fresh(null, args));
        stack.bind(signed.replace("pong", "help"));
        assertFalse(tools.interact(member.source(), member, stack, "right", false, false, null, null));
        stack.bind(signed);
        stack.id = "minecraft:paper";
        assertNull(store.read(stack));
        stack.id = "minecraft:stick";
        assertFalse(tools.interact(member.source(), member, stack, "right", true, false, null, null));
        assertTrue(tools.interact(member.source(), member, stack, "right", false, false, null, null));
        clock.addAndGet(500);
        assertTrue(tools.interact(member.source(), member, stack, "right", false, false, null, null));
        assertEquals(1, store.read(stack).remaining());
        clock.addAndGet(501);
        assertTrue(tools.interact(member.source(), member, stack, "right", false, false, null, null));
        assertEquals(0, stack.count);
        assertEquals(List.of("Alex: /pong", "Alex: /pong"), p.sudoed);
    }

    @Test void delayRespectsLogoutAndConsoleSelectorsAreBlocked() throws Exception {
        var p = new TestPlatform(folder);
        p.timedActionBar = true;
        var member = p.join("Alex", false);
        var store = new NativePowerToolStore(folder);
        var tools = new NativePowerTools<>(p, store, null, System::currentTimeMillis);
        var actions = NativePowerToolEditor.edit(new PowerToolCodec.DecodedInline(PowerToolParameters.EMPTY, null),
                "add --t on-hit --delay 1t message delayed".split(" "));
        var stack = new Stack();
        stack.bind(store.encode(stack.id, NativePowerToolStore.fresh(null, actions)));
        tools.interact(member.source(), member, stack, "on-hit", false, true, "Steve", member.id);
        tools.quit(member.id);
        tools.tick();
        assertTrue(member.lines.isEmpty());
        assertFalse(NativePowerTools.allowedConsole(p.config, "say @a"));
        assertTrue(NativePowerTools.allowedConsole(p.config, "say Alex"));
    }
}
