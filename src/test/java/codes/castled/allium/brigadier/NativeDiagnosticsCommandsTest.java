package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeText;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** /checkperm, /checkcommand and /checkplaceholder on the shared Fabric/NeoForge command layer. */
class NativeDiagnosticsCommandsTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;

    private void start(String config) throws Exception {
        if (config != null) Files.writeString(folder.resolve("config.yml"), config);
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform);
    }

    private List<String> said(TestPlatform.Player player, String command) throws CommandSyntaxException {
        int before = player.lines.size();
        dispatcher.execute(command, player.source());
        List<String> text = player.text();
        return text.subList(before, text.size());
    }

    private List<String> console(String command) throws CommandSyntaxException {
        int before = platform.console.size();
        dispatcher.execute(command, platform.consoleSource());
        return platform.console.subList(before, platform.console.size()).stream().map(line -> line.replaceAll("§.", "")).toList();
    }

    private static void contains(List<String> lines, String... expected) {
        String all = String.join("\n", lines);
        for (String each : expected) assertTrue(all.contains(each), "missing \"" + each + "\" in:\n" + all);
    }

    @Test
    void operatorsOnlyWithEveryLabel() throws Exception {
        start(null);
        TestPlatform.Player member = platform.join("Member", false);
        for (String label : List.of("checkperm", "allium:checkperm", "checkcommand", "allium:checkcommand",
                "checkplaceholder", "allium:checkplaceholder")) {
            assertNotNull(dispatcher.getRoot().getChild(label), label);
            assertFalse(dispatcher.getRoot().getChild(label).canUse(member.source()), label + " is for operators");
        }
    }

    @Test
    void checkpermExplainsDefaultsWithoutLuckPerms() throws Exception {
        start(null);
        TestPlatform.Player admin = platform.join("Admin", true);
        platform.join("Member", false);

        contains(said(admin, "checkperm Member allium.afk"), "Member has allium.afk.",
                "From its default (true); Member is not an op.", "Registered in code with the default true.");
        contains(said(admin, "checkperm Member allium.lockdown"), "Member does not have allium.lockdown.",
                "From its default (op); Member is not an op.", "Registered in code with the default op.");
        contains(said(admin, "checkperm Member some.other.node"), "Member does not have some.other.node.",
                "No plugin declares it and nothing sets it, so only ops have it.");
        contains(said(admin, "checkperm some.other.node"), "Admin has some.other.node.");
        contains(said(admin, "checkperm Member /lockdown"), "Member may not run /lockdown.");
        contains(said(admin, "checkperm Ghost allium.afk"), "Player Ghost not found.");
        contains(console("checkperm allium.afk"), "/checkperm [player] <permission>");
    }

    @Test
    void checkcommandNamesOwnerAliasesAndPermission() throws Exception {
        start(null);
        TestPlatform.Player admin = platform.join("Admin", true);
        platform.join("Member", false);

        List<String> lockdown = said(admin, "checkcommand Member /lockdown");
        contains(lockdown, "Member may not run /lockdown.", "Answered by Allium as /lockdown.", "Permission: allium.lockdown");
        contains(said(admin, "checkcommand Member afk"), "Member may run /afk.", "Permission: allium.afk");
        contains(said(admin, "checkcommand abm"), "Admin may run /abm.", "as /actionbarmsg.",
                "Aliases: actionbarmsg, actionbarmessage", "Permission: allium.actionbarmsg");
        contains(said(admin, "checkcommand Member top"), "Member may not run /top.", "Operators only; it names no permission.");
        contains(console("checkcommand lockdown"), "/lockdown:", "Answered by Allium as /lockdown.");
        contains(console("checkcommand nosuchthing"), "No command /nosuchthing is registered.");
    }

    /** Another mod's wrapper around every command's requirement, like LuckPerms' on NeoForge. */
    private static final class ForeignWrapper implements java.util.function.Predicate<TestPlatform.Source> {
        private final String permission = "command.top";
        private final java.util.function.Predicate<TestPlatform.Source> delegate;

        ForeignWrapper(java.util.function.Predicate<TestPlatform.Source> delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean test(TestPlatform.Source source) {
            return permission != null && delegate.test(source);
        }
    }

    @Test
    void operatorOnlyLooksThroughAnotherModsWrapper() throws Exception {
        start(null);
        com.mojang.brigadier.tree.CommandNode<TestPlatform.Source> top = dispatcher.getRoot().getChild("top");
        assertTrue(NativeDiagnosticsCommands.operatorOnly(platform, top));
        java.lang.reflect.Field requirement = com.mojang.brigadier.tree.CommandNode.class.getDeclaredField("requirement");
        requirement.setAccessible(true);
        requirement.set(top, new ForeignWrapper(top.getRequirement()));
        assertTrue(NativeDiagnosticsCommands.operatorOnly(platform, top), "a wrapper keeping the original in one field");
        assertFalse(NativeDiagnosticsCommands.operatorOnly(platform, dispatcher.getRoot().getChild("afk")));
    }

    @Test
    void checkcommandReportsDisabledCommands() throws Exception {
        start("disabled-commands: [afk]\n");
        TestPlatform.Player admin = platform.join("Admin", true);
        platform.join("Member", false);

        contains(said(admin, "checkcommand Member afk"), "Member may not run /afk.", "Allium's /afk is off in disabled-commands.");
    }

    @Test
    void checkplaceholderFillsForTheNamedPlayer() throws Exception {
        start(null);
        TestPlatform.Player admin = platform.join("Admin", true);
        platform.join("Member", false);

        contains(said(admin, "checkplaceholder player:name"), "%player:name% for Admin: %player:name%",
                "Text Placeholder API is not installed");
        contains(said(admin, "checkplaceholder list"), "Text Placeholder API is not installed");

        platform.placeholders = "Text Placeholder API";
        contains(said(admin, "checkplaceholder Member player:name"), "%player:name% for Member: Member");
        contains(said(admin, "checkplaceholder Hello %player:name%!"), "Hello %player:name%! for Admin: Hello Admin!");
        contains(said(admin, "checkplaceholder hello world"), "hello world for Admin: hello world",
                "Nothing was filled: no installed placeholder matched.");
        contains(said(admin, "checkplaceholder list"), "Text Placeholder API fills %namespace:name%",
                "%player:name%, %server:tps%", "%allium:nickname%");
        assertEquals("%player:name%", NativeDiagnosticsCommands.input("player:name"));
        assertEquals("a b", NativeDiagnosticsCommands.input("a b"));
    }

    @Test
    void luckPermsLineSuggestsItsCommand() throws Exception {
        start(null);
        TestPlatform.Player admin = platform.join("Admin", true);
        NativeDiagnosticsCommands.clickable(platform, admin.source(),
                " - LuckPerms decides it: <click:suggest_command:/lp user Bob permission check a.b><hover:show_text:'Click to fill in the command.'>/lp user Bob permission check a.b</hover></click> shows why.");
        NativeText line = admin.lines.get(admin.lines.size() - 1);
        assertEquals(" - LuckPerms decides it: /lp user Bob permission check a.b shows why.", line.plain());
        NativeText.Part button = line.parts().stream().filter(NativeText.Part::interactive).findFirst().orElseThrow();
        assertEquals("/lp user Bob permission check a.b", button.command);
        assertFalse(button.run, "it fills the chat box rather than running");
        assertEquals("Click to fill in the command.", button.hover);
    }
}
