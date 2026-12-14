package codes.castled.allium.command.diagnostics;

import codes.castled.allium.message.Messages;
import codes.castled.allium.moderation.ServerAccess;
import codes.castled.allium.portable.DiagnosticSearch;
import codes.castled.allium.text.InteractiveText;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** /checkplaceholder, /core placeholder list and /core status. */
class PlaceholderAndStatusTest {

    @Test
    void aBareNameIsOnePlaceholder() {
        assertEquals("%allium_ping%", PlaceholderCheck.input("allium_ping"));
        assertEquals("%player_name% is here", PlaceholderCheck.input(" %player_name% is here "));
        assertEquals("hello world", PlaceholderCheck.input("hello world"), "words without a % stay text");
    }

    @Test
    void anUnchangedResultSaysWhyAndCodesAreShownAsWritten() {
        List<Line> filled = PlaceholderCheck.lines("Steve", "%allium_ping%", "23", true);
        assertEquals(1, filled.size());
        assertEquals("23", filled.get(0).value("{result}"));

        assertEquals(Messages.CHECK_PLACEHOLDER_UNCHANGED, PlaceholderCheck.lines("Steve", "%vault_eco%", "%vault_eco%", true).get(1).message());
        assertEquals(Messages.CHECK_PLACEHOLDER_NO_PAPI, PlaceholderCheck.lines("Steve", "%vault_eco%", "%vault_eco%", false).get(1).message());

        List<Line> coloured = PlaceholderCheck.lines("Steve", "%luckperms_prefix%", "§c[Admin] ", true);
        assertEquals(Messages.CHECK_PLACEHOLDER_RAW, coloured.get(1).message());
        String raw = coloured.get(1).value("{raw}");
        assertEquals("&c[Admin] ", InteractiveText.formatted(raw).toPlainText(), "the code shows as written");
    }

    @Test
    void theListLinksEachPlaceholderAndNamesTheExpansions() {
        CommandCheck.Resolver resolver = (message, replacements) -> message.name() + Arrays.toString(replacements);
        List<Line> lines = PlaceholderCheck.list(List.of("afk", "ping"), List.of("player", "vault"), true, resolver);
        assertEquals("CHECK_PLACEHOLDER_LIST_ENTRY[{key}, afk]&7, CHECK_PLACEHOLDER_LIST_ENTRY[{key}, ping]", lines.get(0).value("{placeholders}"));
        assertEquals(new Line(Messages.CHECK_PLACEHOLDER_LIST_PAPI, "{expansions}", "player, vault"), lines.get(2));
        assertEquals(new Line(Messages.CHECK_PLACEHOLDER_LIST_NO_PAPI), PlaceholderCheck.list(List.of("afk"), List.of(), false, resolver).get(2));
        assertTrue(PlaceholderCheck.keys(null).containsAll(List.of("afk", "nickname", "balance")));
    }

    @Test
    void keywordSearchCombinesDeclaredAndCachedNamesAndShowsUnlistedExpansions() {
        List<String> names = PlaceholderCheck.expansionNames("player",
                List.of("%player_name%", "displayname", "player_ping", "%other_name%"),
                List.of("%player_displayname%", "%player_uuid%"));
        assertEquals(List.of("%player_displayname%", "%player_name%", "%player_ping%", "%player_uuid%"), names);
        assertEquals(List.of("%player_displayname%", "%player_name%"), DiagnosticSearch.matches(names, "NAME"));
        assertEquals(List.of("%player_name%"), DiagnosticSearch.matches(names, "%player_name%"));
        assertEquals(List.of("%vault_…%"), PlaceholderCheck.expansionNames("vault", List.of(), List.of()));
    }

    private static ServerStatus.Facts facts(List<String> off, List<String> failed, ServerAccess.Active lockdown, String update, String staged) {
        return new ServerStatus.Facts("1.1.0", "Paper", "1.21.8", "21.0.5", 3_660_000L, List.of("chat", "moderation"), off, failed,
                List.of(), "SQLite", List.of("LuckPerms"), List.of(), lockdown, null, update, staged, 2, List.of("world"), 10_000_000L);
    }

    @Test
    void theStatusShowsOnlyWhatIsWorthSaying() {
        List<Line> quiet = ServerStatus.lines(facts(List.of(), List.of(), null, null, null));
        assertEquals(new Line(Messages.STATUS_HEADER, "{version}", "1.1.0", "{server}", "Paper 1.21.8", "{java}", "21.0.5", "{uptime}", "1h 1m"),
                quiet.get(0));
        assertEquals(List.of(Messages.STATUS_HEADER, Messages.STATUS_MODULES_ALL, Messages.STATUS_STORAGE, Messages.STATUS_HOOKS,
                Messages.STATUS_PLAYERS), quiet.stream().map(Line::message).toList());

        List<Line> busy = ServerStatus.lines(facts(List.of("economy"), List.of("xray"),
                new ServerAccess.Active(null, "Admin", 10_000_000L - 120_000L), "1.1.1", "1.1.1"));
        assertTrue(busy.contains(new Line(Messages.STATUS_MODULES, "{count}", "2", "{off}", "economy")));
        assertTrue(busy.contains(new Line(Messages.STATUS_FAILED, "{modules}", "xray")));
        assertTrue(busy.contains(new Line(Messages.STATUS_LOCKDOWN, "{duration}", "2m", "{by}", "Admin")));
        assertTrue(busy.contains(new Line(Messages.STATUS_UPDATE_STAGED, "{release}", "1.1.1")));
        assertTrue(busy.stream().noneMatch(line -> line.message() == Messages.STATUS_UPDATE), "a staged release is the news");

        List<String> plain = ServerStatus.plain(facts(List.of(), List.of(), new ServerAccess.Active("r", "Admin", 0L), null, null));
        assertTrue(plain.stream().noneMatch(line -> line.contains("Admin")), "the dump names no one: " + plain);
        assertTrue(plain.contains("Modules off: none"), plain.toString());
    }
}
