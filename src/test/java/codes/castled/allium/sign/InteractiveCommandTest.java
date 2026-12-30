package codes.castled.allium.sign;

import codes.castled.allium.sign.InteractiveCommand.Action;
import codes.castled.allium.sign.InteractiveCommand.Kind;
import codes.castled.allium.sign.InteractiveTargets.Binding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class InteractiveCommandTest {
    private static final List<String> ARGS = InteractiveCommand.arguments("shop", "10", "");

    private static InteractiveCommand edit(InteractiveCommand command, String text) {
        String[] args = text.split(" ");
        return InteractiveCommands.change(command, args[0], args);
    }

    @Test void actionsRoundTripWithAliasesAndOptionalSoundArguments() {
        for (String line : List.of("[player] /warp spawn", "[chat] hello world", "[msg] \"Private message\"",
                "[sound] BLOCK_NOTE_BLOCK_PLING", "[sound] minecraft:block.note_block.pling 0.7 1.2",
                "[delay] 12 ticks", "[console] /give [playerName] stone", "[perm] test.use",
                "[title] Title", "[subtitle] Subtitle", "[actionbar] Text", "[bc] Hello",
                "[msg] {\"text\":\"Welcome\"}")) {
            var action = Action.parse(line);
            assertEquals(action, Action.parse(action.line()));
        }
        assertEquals(Kind.CHAT, Action.parse("[player] hello").kind());
        assertEquals("give Alex stone", Action.parse("[console] /give Alex stone").text());
        assertEquals(12, Action.parse("[delay] 12 ticks").ticks());
        assertEquals(1f, Action.parse("[sound] example").pitch());
        assertEquals("Hi Alex, shop 10", Action.parse("[msg] \"Hi [playerName], $1 $2\"").render("Alex", ARGS, s -> s));
    }

    @Test void lineSelectionsKeepSharedAndMatchingActionsInOrder() {
        var command = InteractiveCommand.create("routes");
        for (String change : List.of("add [msg] Welcome", "add [line:1] [perm] shop.use",
                "add [line:2] [delay] 5", "add [line:1] [player] /warp shop",
                "add [LINE 2] [msg] Waited", "add [msg] Bye")) command = edit(command, change);
        assertTrue(command.hasLineActions());
        assertEquals(List.of("Welcome", "shop.use", "/warp shop", "Bye"),
                command.actionsFor(1).stream().map(Action::text).toList());
        assertEquals(List.of(Kind.MSG, Kind.DELAY, Kind.MSG, Kind.MSG),
                command.actionsFor(2).stream().map(Action::kind).toList());
        assertEquals(List.of("Welcome", "Bye"), command.actionsFor(0).stream().map(Action::text).toList());
        assertEquals(command.actionsFor(0), command.actionsFor(4));
        var changed = edit(command, "set 4 [line:4] [console] say Hello");
        assertTrue(changed.privileged());
        assertFalse(command.privileged());
        assertEquals(Kind.CONSOLE, changed.actionsFor(4).get(1).kind());
        assertFalse(changed.actionsFor(1).stream().anyMatch(a -> a.kind() == Kind.CONSOLE));
        for (Action action : changed.actions()) assertEquals(action, Action.parse(action.line()));
        var only = edit(InteractiveCommand.create("single"), "add [line:3] [msg] Three");
        assertTrue(only.actionsFor(0).isEmpty());
        assertTrue(only.actionsFor(2).isEmpty());
    }

    @Test void invalidActionsAndUntrustedArgumentsFailBeforeDispatch() {
        for (String action : List.of("[line:0] [msg] Oops", "[line:5] [msg] Oops", "[line:1]",
                "[line:2] [line:3] [player] /warp", "[line:4] [console] /$1 test", "give Steve stone", "[unknown] foo", "[msg] \"\"", "[sound] foo NaN",
                "[sound] null 1 3", "[delay] -1", "[delay] 72001", "[perm] *", "[chat] /$1 stop",
                "[console] %player% hi", "[console] /say hi\nstop")) {
            assertThrows(IllegalArgumentException.class, () -> Action.parse(action), action);
        }
        for (String input : List.of("op You", "@a", "/op", "a|b", "%player%", "<click>", "x\nstop")) {
            assertThrows(IllegalArgumentException.class, () -> InteractiveCommand.arguments(input, "", ""));
        }
        assertThrows(IllegalArgumentException.class, () -> Action.parse("[chat] %value%").render("A", ARGS, s -> "/op A"));
        assertThrows(IllegalArgumentException.class, () -> Action.parse("[console] say hi").render("A", ARGS, s -> "say hi\nstop"));
        assertThrows(IllegalArgumentException.class, () -> new Binding(edit(InteractiveCommand.create("x"), "add [msg] $3"), ARGS, true));
        assertNull(InteractiveCommand.header("something [ic:shop]"));
        assertNull(InteractiveCommand.header("[ic:shop|other]"));
        assertEquals("shop", InteractiveCommand.header(" [IC:Shop] "));
    }

    @Test void editorChangesAreImmutableAndConsolePermissionFollowsEveryEdit() {
        var start = InteractiveCommand.create("market");
        var first = edit(start, "add [msg] Hello");
        assertTrue(start.actions().isEmpty());
        var second = edit(first, "set 1 [console] say hello");
        assertTrue(second.privileged());
        assertFalse(first.privileged());
        assertFalse(edit(second, "remove 1").privileged());
        assertEquals(start.id(), second.id());
        assertThrows(IllegalArgumentException.class, () -> edit(first, "set 2 [msg] Test"));
        assertThrows(IllegalArgumentException.class, () -> edit(first, "cooldown -1"));
        assertThrows(IllegalArgumentException.class, () -> edit(first, "line 5 invalid"));
    }

    @Test void publicBindingsRequireOriginalTargetDefinitionAndPublication() {
        var command = edit(edit(InteractiveCommand.create("market"), "public on"), "add [player] /warp $1");
        var binding = new Binding(command, ARGS, true);
        String raw = binding.encode("first");
        assertEquals(binding, Binding.read(raw, "first", name -> command));
        assertNull(Binding.read(raw, "other", name -> command));
        assertNull(Binding.read(raw, "first", name -> null));
        assertNull(Binding.read(raw, "first", name -> edit(command, "public off")));
        assertNull(Binding.read(raw, "first", name -> edit(InteractiveCommand.create(name), "public on")));
        assertNull(Binding.read(raw.replace("|shop|", "|@a|"), "first", name -> command));
        assertNull(Binding.read(raw, "first", name -> edit(command, "add [msg] $3")));
        assertNotNull(Binding.read(new Binding(command, ARGS, false).encode("first"),
                "first", name -> edit(command, "public off")));
    }

    @Test void atomicSaveReloadConflictingDraftsAndBrokenYaml(@TempDir Path temp) throws IOException {
        Path file = temp.resolve("interactive-commands.yml");
        var store = new InteractiveCommandStore(file);
        store.reload();
        var entry = InteractiveCommand.create("Market");
        for (String change : List.of("public on", "line 1 Go to $1", "cooldown 40", "permission shop.use",
                "add [msg] \"Welcome %player%!\"", "add [line:2] [delay] 20 ticks", "add [line:2] [chat] /warp $1")) entry = edit(entry, change);
        store.save(null, entry);
        var draft = edit(entry, "public off");
        var original = entry;
        store.reload();
        var current = store.commands().get("market");
        assertEquals(entry, current);
        assertThrows(IllegalArgumentException.class, () -> store.save(original, draft));
        assertThrows(IllegalArgumentException.class, () -> store.save(null, draft));
        Files.writeString(file, "market:\n  id: invalid\n");
        assertThrows(IOException.class, store::reload);
        assertSame(current, store.commands().get("market"));
        store.save(current, null);
        store.reload();
        assertTrue(store.commands().isEmpty());
    }
}
