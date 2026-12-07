package codes.castled.allium.command.diagnostics;

import codes.castled.allium.command.spec.CommandArgSpec;
import codes.castled.allium.command.spec.CommandMessageKeys;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.message.Messages;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** /checkcommand and /core commands. */
class CommandCheckTest {

    private static final CommandCheck.Resolver RESOLVER = (message, replacements) -> message.name() + Arrays.toString(replacements);

    private static CommandSpec spec(String name, String module, String permission, String... aliases) {
        return new CommandSpec(name, CommandSpec.DEFAULT_NAMESPACE, module, List.of(aliases), "", "/" + name + " <player>",
                "/" + name + " <player>", permission, null, List.<CommandArgSpec>of(), List.of(), CommandMessageKeys.ofOutcomes(Map.of()));
    }

    @Test
    void theStateOrderIsDisabledThenModuleOffThenTaken() {
        CommandCheck.Answer litebans = new CommandCheck.Answer("LiteBans", false, "ban", "litebans.ban", List.of());
        CommandCheck.Answer allium = new CommandCheck.Answer("Allium", true, "ban", null, List.of());
        assertEquals(CommandCheck.State.DISABLED, CommandCheck.state(true, true, litebans));
        assertEquals(CommandCheck.State.MODULE_OFF, CommandCheck.state(false, true, litebans));
        assertEquals(CommandCheck.State.TAKEN, CommandCheck.state(false, false, litebans));
        assertEquals(CommandCheck.State.ON, CommandCheck.state(false, false, allium));
        assertEquals(CommandCheck.State.ON, CommandCheck.state(false, false, null));
        assertEquals("fly", CommandCheck.label("/Fly now"));
        assertEquals("allium:fly", CommandCheck.label("allium:fly"));
    }

    @Test
    void anotherPluginsCommandShowsItsPermissionAndThatAlliumsGaveWay() {
        CommandSpec ban = spec("ban", "moderation", "allium.ban", "tempban");
        CommandCheck.Answer litebans = new CommandCheck.Answer("LiteBans", false, "ban", "litebans.ban", List.of("lban"));
        assertEquals(List.of(
                new Line(Messages.CHECK_COMMAND_MAY_NOT, "{player}", "Steve", "{command}", "ban"),
                new Line(Messages.CHECK_COMMAND_OWNER, "{owner}", "LiteBans", "{name}", "ban"),
                new Line(Messages.CHECK_COMMAND_ALIASES, "{aliases}", "lban"),
                new Line(Messages.CHECK_COMMAND_PERMISSION, "{permission}", "litebans.ban"),
                new Line(Messages.CHECK_COMMAND_TAKEN, "{command}", "ban", "{owner}", "LiteBans"),
                new Line(Messages.CHECK_COMMAND_NAMESPACED, "{command}", "ban")),
                CommandCheck.lines("Steve", false, "ban", litebans, ban, false, null, true));
    }

    @Test
    void alliumsOwnCommandUsesItsSpecPermissionAndSaysWhyItIsOff() {
        CommandSpec fly = spec("fly", "essentials", "allium.fly");
        CommandCheck.Answer allium = new CommandCheck.Answer("Allium", true, "fly", null, List.of());
        assertEquals(List.of(
                new Line(Messages.CHECK_COMMAND_HEADER, "{command}", "fly"),
                new Line(Messages.CHECK_COMMAND_OWNER, "{owner}", "Allium", "{name}", "fly"),
                new Line(Messages.CHECK_COMMAND_PERMISSION, "{permission}", "allium.fly"),
                new Line(Messages.CHECK_COMMAND_MODULE_OFF, "{command}", "fly", "{module}", "essentials")),
                CommandCheck.lines(null, null, "fly", allium, fly, false, "essentials", false));
        // Disabled and yielded: nothing answers it any more.
        assertEquals(List.of(
                new Line(Messages.CHECK_COMMAND_MAY_NOT, "{player}", "Steve", "{command}", "fly"),
                new Line(Messages.CHECK_COMMAND_PERMISSION, "{permission}", "allium.fly"),
                new Line(Messages.CHECK_COMMAND_DISABLED, "{command}", "fly")),
                CommandCheck.lines("Steve", false, "fly", null, fly, true, null, false));
        CommandCheck.Answer vanilla = new CommandCheck.Answer("Minecraft", false, "seed", null, List.of());
        assertEquals(new Line(Messages.CHECK_COMMAND_NO_PERMISSION, "{owner}", "Minecraft"),
                CommandCheck.lines("Steve", true, "seed", vanilla, null, false, null, false).get(2));
    }

    @Test
    void theOverviewCountsWhatAnswersAndListsWhatIsOffOrTaken() {
        Map<String, List<CommandCheck.Entry>> byModule = new LinkedHashMap<>();
        byModule.put("chat", List.of(new CommandCheck.Entry(spec("nick", "chat", "allium.nick"), CommandCheck.State.DISABLED, null),
                new CommandCheck.Entry(spec("realname", "chat", "allium.realname"), CommandCheck.State.ON, null)));
        byModule.put("economy", List.of(new CommandCheck.Entry(spec("pay", "economy", "allium.pay"), CommandCheck.State.MODULE_OFF, null)));
        byModule.put("moderation", List.of(new CommandCheck.Entry(spec("ban", "moderation", "allium.ban"), CommandCheck.State.TAKEN, "LiteBans")));
        List<Line> lines = CommandCheck.summary(byModule, Set.of("economy"), RESOLVER);
        assertEquals(new Line(Messages.COMMANDS_HEADER, "{total}", "4", "{on}", "1"), lines.get(0));
        assertEquals("COMMANDS_MODULE[{module}, chat, {count}, 2]&7, COMMANDS_MODULE_OFF[{module}, economy]&7, COMMANDS_MODULE[{module}, moderation, {count}, 1]",
                lines.get(1).value("{modules}"));
        assertEquals(new Line(Messages.COMMANDS_DISABLED, "{commands}", "/nick"), lines.get(2));
        assertEquals(new Line(Messages.COMMANDS_TAKEN, "{commands}", "/ban (LiteBans)"), lines.get(3));

        List<Line> chat = CommandCheck.module("chat", byModule.get("chat"), false, RESOLVER);
        assertEquals(new Line(Messages.COMMANDS_MODULE_HEADER, "{module}", "chat", "{count}", "2"), chat.get(0));
        assertEquals("COMMANDS_ENTRY_DISABLED[{command}, nick]&8, COMMANDS_ENTRY[{command}, realname, {usage}, /realname <player>, {permission}, allium.realname]",
                chat.get(1).value("{commands}"));
        assertEquals(Messages.COMMANDS_MODULE_HEADER_OFF, CommandCheck.module("economy", byModule.get("economy"), true, RESOLVER).get(0).message());
    }
}
