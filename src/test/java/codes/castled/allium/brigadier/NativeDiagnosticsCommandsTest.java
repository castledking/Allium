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

/** Diagnostic checks and searches on the shared Fabric/NeoForge command layer. */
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
                "checkplaceholder", "allium:checkplaceholder", "searchperm", "allium:searchperm",
                "searchcommand", "allium:searchcommand", "searchplaceholder", "allium:searchplaceholder")) {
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
    void keywordDiscoveryLeavesPlaceholderHandlersAndTargetsAlone() throws Exception {
        start(null);
        TestPlatform.Player admin = platform.join("Admin", true);
        platform.join("Member", false);
        platform.placeholders = "Text Placeholder API";
        platform.placeholderIds = List.of("player:name", "server:tps", "allium:nickname");
        int before = platform.placeholderExpansions;

        contains(said(admin, "searchplaceholder NAME"), "%allium:nickname%, %player:name%");
        contains(console("allium:searchplaceholder %player:name%"), "%player:name%");
        contains(said(admin, "searchplaceholder unknown"), "No names match unknown.");
        contains(said(admin, "searchcommand /lockdown"), "/allium:lockdown, /lockdown");
        contains(console("searchperm afk.message"), "allium.afk.message");
        contains(console("searchperm"), "/searchperm <keyword>");
        assertEquals(before, platform.placeholderExpansions);

        contains(said(admin, "checkplaceholder Member %player:name%"), "%player:name% for Member: Member");
        contains(said(admin, "checkplaceholder NAME"), "%NAME% for Admin: %NAME%");
        contains(said(admin, "checkcommand Member lockdown"), "Member may not run /lockdown.");
        contains(said(admin, "checkperm Member allium.afk"), "Member has allium.afk.");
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

    @SuppressWarnings("unchecked")
    private static com.mojang.brigadier.Command<TestPlatform.Source> foreignCommand() {
        return (com.mojang.brigadier.Command<TestPlatform.Source>) java.lang.reflect.Proxy.newProxyInstance(
                com.mojang.brigadier.Command.class.getClassLoader(), new Class<?>[]{com.mojang.brigadier.Command.class},
                (proxy, method, args) -> method.getName().equals("run") ? 1 : method.invoke(new Object(), args));
    }

    /** Like the command spy: Allium's wrapper keeping the real command in one field. */
    private static final class Spying implements com.mojang.brigadier.Command<TestPlatform.Source> {
        private final com.mojang.brigadier.Command<TestPlatform.Source> delegate;

        Spying(com.mojang.brigadier.Command<TestPlatform.Source> delegate) {
            this.delegate = delegate;
        }

        @Override
        public int run(com.mojang.brigadier.context.CommandContext<TestPlatform.Source> context)
                throws com.mojang.brigadier.exceptions.CommandSyntaxException {
            return delegate.run(context);
        }
    }

    @Test
    void statusCommandsAndDumpAreForStaff() throws Exception {
        start(null);
        TestPlatform.Player member = platform.join("Member", false);
        com.mojang.brigadier.tree.CommandNode<TestPlatform.Source> core = dispatcher.getRoot().getChild("core");
        for (String sub : List.of("status", "commands", "dump")) {
            assertNotNull(core.getChild(sub), sub);
            assertFalse(core.getChild(sub).canUse(member.source()), sub + " is for operators");
        }
    }

    @Test
    void statusReportsServerAccessAndPlayers() throws Exception {
        start(null);
        TestPlatform.Player admin = platform.join("Admin", true);
        platform.join("Member", false);
        List<String> lines = said(admin, "core status");
        contains(lines, "Allium v", "Java " + System.getProperty("java.version"), "Storage: files", "Players online: 2");
        assertFalse(String.join("\n", lines).contains("Lockdown"));

        dispatcher.execute("lockdown", admin.source());
        contains(said(admin, "allium status"), "Lockdown has been on for", "turned on by Admin.");
    }

    @Test
    void commandsListsAlliumsCommandsAndWhatIsOffOrTaken() throws Exception {
        Files.writeString(folder.resolve("config.yml"), "disabled-commands: [afk]\n");
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        platform.dispatcher = dispatcher;
        dispatcher.register(com.mojang.brigadier.builder.LiteralArgumentBuilder.<TestPlatform.Source>literal("seen")
                .executes(new Spying(foreignCommand())));
        NativeCommands.register(dispatcher, platform);
        TestPlatform.Player admin = platform.join("Admin", true);
        // Like /tell and /xp: a node that only redirects is owned by whoever owns its target.
        com.mojang.brigadier.tree.CommandNode<TestPlatform.Source> redirect = com.mojang.brigadier.builder.LiteralArgumentBuilder
                .<TestPlatform.Source>literal("whisper").redirect(dispatcher.getRoot().getChild("abm")).build();
        assertEquals("Allium", NativeDiagnosticsCommands.ownerName(redirect));

        List<String> lines = said(admin, "core commands");
        contains(lines, "Allium commands answer here. Click one to fill it in.", "/actionbarmsg", "Page 1/",
                "Off in disabled-commands: /afk", "Another plugin answers: /seen (Minecraft or another mod)");
        NativeText entries = admin.lines.get(admin.lines.size() - 4);
        NativeText.Part abm = entries.parts().stream().filter(part -> part.text.contains("/actionbarmsg")).findFirst().orElseThrow();
        assertEquals("/actionbarmsg ", abm.command);
        assertFalse(abm.run);
        assertTrue(abm.hover.replaceAll("§.", "").contains("Permission: allium.actionbarmsg"), abm.hover);
        contains(said(admin, "core commands 2"), "Page 2/");
        contains(said(admin, "checkcommand seen"), "Answered by Minecraft or another mod as /seen.",
                "Allium also has /seen; Minecraft or another mod's answers first.", "/allium:seen still runs Allium's.");
    }

    @Test
    void dumpWritesAFileWithSecretsHidden() throws Exception {
        start("disabled-commands: []\nstorage:\n  mysql:\n    host: db.example.com\n    password: hunter2\n");
        TestPlatform.Player admin = platform.join("Overseer7", true);
        contains(said(admin, "core dump"), "Wrote ", "dumps/dump-", "are hidden; read it before you share it.");
        Path dumps = folder.resolve("dumps");
        List<Path> written;
        try (var list = Files.list(dumps)) {
            written = list.toList();
        }
        assertEquals(1, written.size());
        String text = Files.readString(written.get(0));
        for (String part : List.of("# Allium dump, ", "== Status ==", "Storage: files", "== Commands ==", "Allium commands: ",
                "== config.yml ==", "host: <hidden>", "password: <hidden>", "== Files in plugins/")) {
            assertTrue(text.contains(part), "missing " + part + " in:\n" + text);
        }
        assertFalse(text.contains("hunter2") || text.contains("db.example.com"));
        assertFalse(text.contains("Overseer7"), "no player is named: " + text.lines().filter(l -> l.contains("Overseer7")).toList());
    }
}
