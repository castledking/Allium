package codes.castled.allium.brigadier;

import codes.castled.allium.portable.DirectMessages;
import codes.castled.allium.portable.NativeDiscordRelay;
import codes.castled.allium.portable.NativeEconomy;
import codes.castled.allium.portable.NativeHideConfig;
import codes.castled.allium.portable.NativeModeration;
import codes.castled.allium.portable.NativePlayerInfo;
import codes.castled.allium.portable.NativeRtpRuntime;
import codes.castled.allium.portable.NativeText;
import codes.castled.allium.portable.NativeTextPages;
import codes.castled.allium.portable.NativeUsageTable;
import codes.castled.allium.portable.TeleportRequests;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** /help, usage cards and hide.yml on the shared Fabric/NeoForge command layer, against a real dispatcher. */
class NativeHelpHideTest {
    @TempDir
    Path folder;

    TestPlatform platform;
    CommandDispatcher<TestPlatform.Source> dispatcher;
    NativeHide hide;
    NativeModeration.SessionState moderation;

    @BeforeEach
    void register() {
        platform = new TestPlatform(folder);
        dispatcher = new CommandDispatcher<>();
        // Stand-ins for vanilla commands Allium shares the tree with.
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("help").executes(ctx -> 7));
        CommandNode<TestPlatform.Source> msg = dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("msg").executes(ctx -> 1));
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("tell").redirect(msg));
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("gamemode")
                .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("creative").executes(ctx -> 1))
                .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("survival").executes(ctx -> 1)));
        platform.dispatcher = dispatcher;
        hide = new NativeHide();
        moderation = new NativeModeration.SessionState();
        NativeCommands.register(dispatcher, platform, new TeleportRequests(), new DirectMessages(),
                new NativeEconomy.PendingConfirmations(), new NativePlayerInfo.SessionState(),
                new NativeTextPages.BroadcastState(), moderation, new NativeDiscordRelay(),
                new NativeRtpRuntime(), hide);
        NativeCommandTree.register(dispatcher, LiteralArgumentBuilder.<TestPlatform.Source>literal("allium:probe")
                .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("open").executes(ctx -> 1))
                .then(LiteralArgumentBuilder.<TestPlatform.Source>literal("secret").executes(ctx -> 1)), "probe", "pr");
    }

    private int run(TestPlatform.Player player, String command) throws CommandSyntaxException {
        return dispatcher.execute(command, player.source());
    }

    private boolean usable(TestPlatform.Player player, String label) {
        CommandNode<TestPlatform.Source> node = dispatcher.getRoot().getChild(label);
        return node != null && node.canUse(player.source());
    }

    @Test
    void hideResolveReportsTheDefaultAfkPermissionForNonOperators() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        TestPlatform.Player member = platform.join("Member", false);
        assertEquals(1, run(member, "afk"));
        assertEquals(1, run(admin, "core hide resolve Member afk"));
        String resolution = admin.text().get(admin.text().size() - 1);
        assertTrue(resolution.contains("allowed yes"), resolution);
        assertTrue(resolution.contains("allium.afk"), resolution);
        assertTrue(resolution.contains("default allow"), resolution);
    }

    @Test
    void afkMessageRequiresPermissionWhileTheBaseCommandRemainsPublic() throws Exception {
        TestPlatform.Player member = platform.join("Member", false);
        assertEquals(0, run(member, "away Tea break"));
        assertTrue(member.text().stream().anyMatch(line -> line.contains("permission to set an AFK message")));
        assertEquals(1, run(member, "afk"));
        assertTrue(member.text().stream().anyMatch(line -> line.contains("You are now AFK.")));

        TestPlatform.Player operator = platform.join("Admin", true);
        assertEquals(1, run(operator, "allium:afk Tea break"));
        assertTrue(operator.text().stream().anyMatch(line -> line.contains("Tea break")));
    }

    @Test
    void disabledAliasesYieldTheWholeFamilyAtStartupAndLeaveVanillaCommands() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        Files.writeString(folder.resolve("config.yml"), "disabled-commands: [' /ALLIUM:PM ', help, /ALLIUM:PONG]\n");
        platform.config.reload();
        dispatcher = new CommandDispatcher<>();
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("help").executes(ctx -> 7));
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("msg").executes(ctx -> 8));
        platform.dispatcher = dispatcher;
        NativeCommands.register(dispatcher, platform);

        for (String label : List.of("allium:msg", "pm", "allium:m", "allium:help", "ping", "pong", "allium:ping", "allium:pong")) {
            assertNull(dispatcher.getRoot().getChild(label), label);
        }
        assertEquals(7, run(admin, "help"));
        assertEquals(8, run(admin, "msg"));
        assertThrows(CommandSyntaxException.class, () -> run(admin, "pm Admin hi"));
    }

    @Test
    void reloadedDisabledCommandsHideTheirAliasesAndBlockPreparsedExecution() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        var parsed = dispatcher.parse("away", admin.source());
        assertTrue(usable(admin, "afk"));
        assertTrue(usable(admin, "allium:away"));
        Files.writeString(folder.resolve("config.yml"), "disabled-commands: [AWAY, help]\n");
        assertEquals(1, run(admin, "allium reload"));

        assertFalse(usable(admin, "afk"));
        assertFalse(usable(admin, "allium:away"));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute(parsed));
        assertEquals(7, run(admin, "help"));
        assertTrue(admin.text().stream().anyMatch(line -> line.contains("restart") && line.contains("afk")));

        Files.writeString(folder.resolve("config.yml"), "disabled-commands: []\n");
        assertEquals(1, run(admin, "allium reload"));
        assertTrue(usable(admin, "away"));
        assertEquals(1, dispatcher.execute(parsed));
    }

    @Test
    void sourceLessCommandBoxesKeepTheUnderlyingPermissionAndRespectLiveChanges() throws Exception {
        var admin = platform.join("Admin", true);
        var member = platform.join("Member", false);
        var root = dispatcher.getRoot().getChild("allium:tpo");
        var requirement = root.getRequirement();
        assertSame(platform.operatorCheck, NativeCommandTree.enabledRequirement(requirement));
        for (String label : List.of("allium:tpo", "world", "gmc", "fly", "allium:heal", "mods")) {
            assertSame(platform.operatorCheck,
                    NativeCommandTree.enabledRequirement(dispatcher.getRoot().getChild(label).getRequirement()), label);
        }
        assertSame(platform.operatorCheck, dispatcher.getRoot().getChild("core").getChild("reload").getRequirement());
        assertTrue(platform.operatorDefault(source -> true).test(member.source()), "explicit grants win");
        assertFalse(platform.operatorDefault(source -> false).test(admin.source()), "explicit denials win");
        assertTrue(NativeCommandTree.enabledRequirement(requirement).test(admin.source()));
        assertFalse(NativeCommandTree.enabledRequirement(requirement).test(member.source()));
        Files.writeString(folder.resolve("config.yml"), "disabled-commands: [tpo]\n");
        assertEquals(1, run(admin, "core reload"));
        assertNull(NativeCommandTree.enabledRequirement(requirement));
        assertFalse(usable(admin, "allium:tpo"));
    }

    @Test
    void reloadAlsoGuardsChildCommandsAndCardsButNeverBlocksForeignNames() throws Exception {
        var admin = platform.join("Admin", true);
        var child = dispatcher.parse("pr open", admin.source());
        var usage = dispatcher.parse("allium:probe", admin.source());
        assertEquals(1, dispatcher.execute(child));
        Files.writeString(folder.resolve("config.yml"), "disabled-commands: [minecraft:help, /allium:pr, bogus, /money]\n");
        assertEquals(1, run(admin, "core reload"));
        for (String label : List.of("pr", "probe", "allium:pr", "allium:probe", "eco", "money", "economy")) {
            assertFalse(usable(admin, label), label);
        }
        assertTrue(usable(admin, "balance"));
        assertTrue(usable(admin, "allium:help"));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute(child));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute(usage));
        assertTrue(admin.treeRefreshes > 0);
    }

    @Test
    void enablingAYieldedFamilyNeedsARebuildAndCannotClaimAnotherModsNode() throws Exception {
        var admin = platform.join("Admin", true);
        Files.writeString(folder.resolve("config.yml"), "disabled-commands: [nickname]\n");
        platform.config.reload();
        platform.dispatcher = dispatcher = new CommandDispatcher<>();
        NativeCommands.register(dispatcher, platform);
        dispatcher.register(LiteralArgumentBuilder.<TestPlatform.Source>literal("nick").executes(ctx -> 21));
        Files.writeString(folder.resolve("config.yml"), "disabled-commands: []\n");
        assertEquals(1, run(admin, "core reload"));
        assertEquals(21, run(admin, "nick"));
        assertFalse(usable(admin, "allium:nick"));
        assertTrue(admin.text().stream().anyMatch(line -> line.contains("restart") && line.contains("nick")));
    }

    // -- Usage cards --

    @Test
    void incompleteCommandShowsItsUsageCardNarrowedToWhereTheSenderStopped() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        run(admin, "allium hide group");
        List<String> card = admin.text();
        assertEquals("Command Help ─ /allium", card.get(0));
        assertTrue(card.contains("Usage(s):"), card.toString());
        assertTrue(card.stream().anyMatch(line -> line.startsWith("/allium hide group <name> create <whitelist|blacklist>")), card.toString());
        assertTrue(card.stream().noneMatch(line -> line.startsWith("/allium version")), "narrowed to group: " + card);

        NativeText first = admin.lines.get(3);
        assertEquals("/allium hide group ", first.parts().get(0).command, "clicking suggests the words before the first argument");
        assertFalse(first.parts().get(0).run);
    }

    @Test
    void usageCardUsesTheLabelTypedAndTheTableDescription() throws Exception {
        TestPlatform.Player admin = platform.join("Admin", true);
        run(admin, "core");
        List<String> card = admin.text();
        assertEquals("Command Help ─ /core", card.get(0));
        assertTrue(card.get(1).startsWith("Description: "), card.toString());
        assertTrue(card.stream().anyMatch(line -> line.startsWith("/core hide enabled <true|false> - ")),
                "forms carry command-usages.tsv descriptions: " + card);
    }

    @Test
    void aliasesShareChildrenInsteadOfRedirecting() {
        CommandNode<TestPlatform.Source> alias = dispatcher.getRoot().getChild("probe");
        CommandNode<TestPlatform.Source> canonical = dispatcher.getRoot().getChild("allium:probe");
        assertNull(alias.getRedirect());
        assertSame(canonical.getChild("open"), alias.getChild("open"));
        NativeCommandTree<TestPlatform.Source> tree = NativeCommandTree.of(dispatcher);
        assertEquals("probe", tree.canonicalOf("pr"));
        assertTrue(tree.labelsOf("probe").containsAll(Arrays.asList("allium:probe", "probe", "pr", "allium:pr")));
    }

    // -- /help --

    @Test
    void helpReplacesVanillaHelpAndPagesClickably() throws Exception {
        TestPlatform.Player player = platform.join("Steve", false);
        assertEquals(1, run(player, "help"), "Allium's /help runs instead of the vanilla one");
        List<String> page = player.text();
        assertTrue(page.get(1).startsWith("Help Menu ─ Page 1/"), page.toString());
        assertTrue(page.stream().anyMatch(line -> line.startsWith("▪ /afk ─ Toggle AFK")), page.toString());

        NativeText footer = player.lines.get(player.lines.size() - 2);
        NativeText.Part next = footer.parts().get(footer.parts().size() - 1);
        assertEquals("/help 2", next.command);
        assertTrue(next.run);

        player.lines.clear();
        run(player, "help heal");
        assertTrue(player.text().contains("Unknown command: heal"), "operator-only commands are left out: " + player.text());
    }

    @Test
    void helpCommandPageListsFormsAndAliasesFindIt() throws Exception {
        TestPlatform.Player player = platform.join("Steve", false);
        run(player, "help tpask");
        List<String> page = player.text();
        assertTrue(page.contains("Command Help ─ /tpa"), page.toString());
        assertTrue(page.stream().anyMatch(line -> line.startsWith("Usage: /tpa <")), page.toString());
    }

    @Test
    void helpSuggestsCloseSpellings() throws Exception {
        TestPlatform.Player player = platform.join("Steve", false);
        run(player, "help tpz");
        List<String> page = player.text();
        assertTrue(page.contains("Did you mean one of these?"), page.toString());
        assertTrue(page.stream().anyMatch(line -> line.contains("/tpa")), page.toString());
    }

    // -- hide.yml --

    private void writeHide(String... lines) throws IOException {
        Files.write(folder.resolve("modules/hide.yml"), Arrays.asList(lines), StandardCharsets.UTF_8);
        hide.reload(folder);
        hide.tick(platform, platform.consoleSource());
    }

    @Test
    void hideFiltersRootsAndWordsForPlayersButNotForBypassOrConsole() throws Exception {
        writeHide("settings:", "  enabled: true", "groups:", "  default:", "    whitelist: true",
                "    commands: [help, tpa, 'probe open', tell]");
        TestPlatform.Player player = platform.join("Steve", false);
        TestPlatform.Player op = platform.join("Admin", true);

        assertTrue(usable(player, "tpa"));
        assertTrue(usable(player, "tpask"), "an alias of an allowed Allium command is allowed");
        assertFalse(usable(player, "allium:tpa"), "namespaced labels stay hidden from players");
        assertFalse(usable(player, "gamemode"));
        assertTrue(usable(player, "probe"), "a root is reachable when a subcommand of it is allowed");
        assertTrue(dispatcher.getRoot().getChild("probe").getChild("open").canUse(player.source()));
        assertFalse(dispatcher.getRoot().getChild("probe").getChild("secret").canUse(player.source()));
        assertTrue(usable(player, "msg"), "a hidden command that an allowed alias redirects to stays reachable");
        assertThrows(CommandSyntaxException.class, () -> run(player, "probe secret"));

        assertTrue(usable(op, "gamemode"), "operators bypass");
        assertTrue(usable(op, "allium:tpa"));
        assertTrue(dispatcher.getRoot().getChild("gamemode").canUse(platform.consoleSource()), "the console is never filtered");
    }

    @Test
    void blacklistGroupDeniesSubcommandsByAnyLabel() throws Exception {
        writeHide("settings:", "  enabled: true", "groups:", "  default:", "    whitelist: false",
                "    commands: ['gamemode creative', 'pr secret']");
        TestPlatform.Player player = platform.join("Steve", false);
        CommandNode<TestPlatform.Source> gamemode = dispatcher.getRoot().getChild("gamemode");
        assertTrue(gamemode.canUse(player.source()));
        assertFalse(gamemode.getChild("creative").canUse(player.source()));
        assertTrue(gamemode.getChild("survival").canUse(player.source()));
        assertFalse(dispatcher.getRoot().getChild("probe").getChild("secret").canUse(player.source()),
                "a rule written with an alias covers the command under every label");
    }

    @Test
    void changingHideResendsCommandListsAndDisablingRestoresEverything() throws Exception {
        TestPlatform.Player player = platform.join("Steve", false);
        writeHide("settings:", "  enabled: true", "groups:", "  default:", "    commands: [help]");
        assertTrue(player.treeRefreshes > 0, "players get their command list again");
        assertFalse(usable(player, "tpa"));
        writeHide("settings:", "  enabled: false");
        assertTrue(usable(player, "tpa"));
    }

    @Test
    void invalidHideFileBlocksEveryoneButBypass() throws Exception {
        writeHide("settings:", "  enabled: maybe");
        TestPlatform.Player player = platform.join("Steve", false);
        TestPlatform.Player op = platform.join("Admin", true);
        assertFalse(usable(player, "tpa"));
        assertTrue(usable(op, "tpa"));
    }

    @Test
    void hideCommandEditsTheFileAndAppliesIt() throws Exception {
        Files.copy(Paths.get("src/main/resources/modules/hide.yml"), folder.resolve("modules/hide.yml"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        hide.reload(folder);
        TestPlatform.Player op = platform.join("Admin", true);
        TestPlatform.Player player = platform.join("Steve", false);

        run(op, "allium hide enabled true");
        run(op, "allium hide group default add -c probe");
        hide.tick(platform, platform.consoleSource());
        assertTrue(usable(player, "probe"));
        assertFalse(usable(player, "gamemode"));

        List<String> file = Files.readAllLines(folder.resolve("modules/hide.yml"));
        assertTrue(file.get(0).startsWith("#"), "comments are kept");
        assertTrue(file.contains("  enabled: true"), "booleans stay booleans: " + file);
        assertTrue(Files.exists(folder.resolve("modules/hide.yml.before-edit")));
        assertTrue(NativeHideConfig.read(file).policy.select(Arrays.asList("default")).get(0).commands().contains("probe"));
        assertTrue(op.text().contains("[Allium] Hide configuration updated.") || op.text().stream().anyMatch(l -> l.endsWith("Hide configuration updated.")),
                op.text().toString());
    }

    @Test
    void unscopedGroupAddUsesTheCommandsListWhenTabsFollowIt() throws Exception {
        writeHide("settings:", "  enabled: true", "groups:", "  default:", "    commands: [help]",
                "    tabcompletes: [\"^\", list]");
        TestPlatform.Player op = platform.join("Admin", true);
        run(op, "allium hide group default add probe");

        List<String> lines = Files.readAllLines(folder.resolve("modules/hide.yml"));
        var saved = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(folder.resolve("modules/hide.yml").toFile());
        assertEquals(List.of("help", "probe"), saved.getStringList("groups.default.commands"));
        assertEquals(List.of("^", "list"), saved.getStringList("groups.default.tabcompletes"));
        assertTrue(NativeHideConfig.read(lines).policy.select(List.of("default")).get(0).allowsNormalized("probe", true));
        assertTrue(op.text().stream().anyMatch(line -> line.contains("Tab completion follows the commands list (^)")));
    }

    @Test
    void hideAdminWithoutVanishSightCannotCompleteOrInspectAVanishedPlayer() throws Exception {
        var staff = platform.join("Staff", false);
        var source = new TestPlatform.Source(staff, true);
        var target = platform.join("Hidden", false);
        assertEquals(1, dispatcher.execute("core hide user Hidden info", source));
        moderation.setVanished(platform.id(target), true);
        assertTrue(dispatcher.getCompletionSuggestions(dispatcher.parse("core hide user Hi", source)).get().isEmpty());
        assertEquals(0, dispatcher.execute("core hide user Hidden info", source));
        assertEquals(0, dispatcher.execute("core hide resolve Hidden help", source));
    }

    @Test
    void coreHideListsDirectRulesCompletesEditsAndInspectsTheTargetsTree() throws Exception {
        writeHide("settings:", "  enabled: true", "groups:", "  base:", "    commands: [help]",
                "  default:", "    commands: [gamemode survival, //wand]", "    tabcompletes: ['^', list]",
                "    inherits:", "      commands: [base]");
        TestPlatform.Player op = platform.join("Admin", true);
        TestPlatform.Player member = platform.join("Steve", false);
        Path file = folder.resolve("modules/hide.yml");
        String before = Files.readString(file);
        assertThrows(CommandSyntaxException.class, () -> run(member, "core hide user Steve info"));
        assertEquals(1, run(op, "core hide group DEFAULT list"));
        assertTrue(op.text().stream().anyMatch(line -> line.contains("Command parents base")));
        assertTrue(op.text().stream().anyMatch(line -> line.contains("Command rules (2) gamemode survival, //wand")));
        assertTrue(op.text().stream().anyMatch(line -> line.contains("Tab rules (2) ^, list")));
        for (String action : List.of("add", "remove")) {
            String base = "core hide group default " + action + " ";
            String typed = base + "-c gamemode su";
            var completions = dispatcher.getCompletionSuggestions(dispatcher.parse(typed, op.source())).get().getList();
            assertEquals(List.of(base + "-c gamemode survival"), completions.stream().map(s -> s.apply(typed)).toList());
            assertTrue(dispatcher.getCompletionSuggestions(dispatcher.parse(base + "-t li", op.source()))
                    .get().getList().stream().anyMatch(s -> s.getText().equals("list")));
            assertTrue(dispatcher.getCompletionSuggestions(dispatcher.parse(base + "he", op.source())).get().isEmpty());
        }
        assertTrue(dispatcher.getCompletionSuggestions(dispatcher.parse("core hide user st", op.source()))
                .get().getList().stream().anyMatch(s -> s.getText().equals("Steve")));
        assertEquals(1, run(op, "core hide user Steve info"));
        assertTrue(op.text().stream().anyMatch(line -> line.contains("Steve") && line.contains("Hide groups default")));
        String commands = op.text().stream().filter(line -> line.contains("Available commands")).findFirst().orElseThrow();
        assertTrue(commands.contains("/help") && commands.contains("/gamemode survival"), commands);
        assertFalse(commands.contains("/tpa") || commands.contains("creative"), commands);
        assertEquals(0, run(op, "core hide user Offline info"));
        assertEquals(before, Files.readString(file));
    }

    @Test
    void coreHideCreatesAndRemovesGroupsWithInheritedRules() throws Exception {
        writeHide("settings:", "  enabled: false", "groups:", "  default:", "    commands: [help]");
        TestPlatform.Player op = platform.join("Admin", true);
        TestPlatform.Player player = platform.join("Steve", false);
        assertThrows(CommandSyntaxException.class, () -> run(player, "core hide creategroup blocked"));
        assertEquals(1, run(op, "core hide creategroup Builders"));
        assertEquals(1, run(op, "core hide group Builders add home"));
        assertTrue(dispatcher.getCompletionSuggestions(dispatcher.parse("core hide group default inherit bu", op.source()))
                .get().getList().stream().anyMatch(suggestion -> suggestion.getText().equals("builders")));
        assertEquals(1, run(op, "core hide group default inherit Builders"));
        assertTrue(hide.config().policy.select(List.of("default")).get(0).allows("home", false));
        assertTrue(hide.config().policy.select(List.of("default")).get(0).allows("home", true));
        assertEquals(0, run(op, "core hide group Builders inherit default"), "cycles are refused");
        assertEquals(1, run(op, "core hide group default inherit commands BUILDERS"));
        assertEquals(1, run(op, "core hide group default inherit tabcompletes Builders"));

        Path file = folder.resolve("modules/hide.yml");
        NativeHideConfig before = NativeHideConfig.load(file);
        assertTrue(before.policy.select(List.of("builders")).get(0).whitelist());
        assertTrue(before.policy.select(List.of("default")).get(0).allows("home", false));
        assertTrue(before.policy.select(List.of("default")).get(0).allows("home", true));
        String original = Files.readString(file);
        assertEquals(0, run(op, "core hide creategroup BUILDERS blacklist"));
        assertEquals(original, Files.readString(file));

        assertTrue(dispatcher.getCompletionSuggestions(dispatcher.parse("core hide removegroup bu", op.source()))
                .get().getList().stream().anyMatch(suggestion -> suggestion.getText().equals("builders")));
        assertEquals(1, run(op, "core hide removegroup BUILDERS"));
        NativeHideConfig after = NativeHideConfig.load(file);
        assertEquals(List.of("default"), after.groupNames());
        assertFalse(after.policy.select(List.of("default")).get(0).allows("home", false));
        assertFalse(after.policy.select(List.of("default")).get(0).allows("home", true));
        assertEquals(original, Files.readString(folder.resolve("modules/hide.yml.before-edit")));
    }

    // -- Shared pieces --

    @Test
    void bundledUsageTableDescribesCommandsAndForms() throws IOException {
        NativeUsageTable table;
        try (BufferedReader reader = Files.newBufferedReader(Paths.get("src/main/resources/command-usages.tsv"))) {
            table = NativeUsageTable.parse(reader);
        }
        assertFalse(table.family("tpa").description.isEmpty());
        assertSame(table.family("allium"), table.family("core"));
        assertFalse(table.family("allium:allium").describe("hide enabled <true|false>").isEmpty());
        assertFalse(table.family("allium").describe("HIDE   enabled (true|false)").isEmpty(), "spacing, case and brackets do not matter");
        assertEquals(table.family("allium").describe("hide group <name> create <whitelist|blacklist>"),
                table.family("allium").describe("hide group <name> create <blacklist|whitelist>"),
                "older Brigadier lists choices alphabetically");
    }

    @Test
    void scopedRuleListParsesFlags() {
        NativeHide.Scoped plain = NativeHide.scoped("tpa, //wand");
        assertEquals(Arrays.asList("commands", "tabcompletes"), plain.scopes);
        assertEquals(Arrays.asList("tpa", "/wand"), plain.rules);
        assertEquals(Arrays.asList("commands"), NativeHide.scoped("-c home").scopes);
        assertNull(NativeHide.scoped("-x home"));
        assertNull(NativeHide.scoped("-c"));
    }
}
