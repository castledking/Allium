package codes.castled.allium.portable;

import org.junit.jupiter.api.Test;

import static codes.castled.allium.portable.SilentActions.Notice.NAMED;
import static codes.castled.allium.portable.SilentActions.Notice.NONE;
import static codes.castled.allium.portable.SilentActions.Notice.PLAIN;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SilentActionsTest {

    @Test
    void stripRemovesEveryFlagAndKeepsTheRest() {
        SilentActions.Parsed parsed = SilentActions.strip(new String[]{"-s", "Steve", "-S"});
        assertTrue(parsed.silent());
        assertArrayEquals(new String[]{"Steve"}, parsed.args());
        String[] plain = {"Steve", "-silent", "s"};
        SilentActions.Parsed untouched = SilentActions.strip(plain);
        assertFalse(untouched.silent());
        assertSame(plain, untouched.args(), "nothing to strip keeps the array");
        assertEquals(0, SilentActions.strip(null).args().length);
    }

    @Test
    void freezeOnlyConsumesATrailingFlag() {
        String[] reason = {"Steve", "on", "typed", "-s", "in chat"};
        SilentActions.Parsed plain = SilentActions.strip("freeze", reason);
        assertFalse(plain.silent());
        assertSame(reason, plain.args());

        SilentActions.Parsed silent = SilentActions.strip("freeze", new String[]{"Steve", "on", "reason", "-S"});
        assertTrue(silent.silent());
        assertArrayEquals(new String[]{"Steve", "on", "reason"}, silent.args());
    }

    @Test
    void completionKeepsTheWordBeingTyped() {
        assertArrayEquals(new String[]{"St"}, SilentActions.stripForCompletion(new String[]{"-s", "St"}));
        assertArrayEquals(new String[]{"Steve", "-s"}, SilentActions.stripForCompletion(new String[]{"Steve", "-s"}));
        assertTrue(SilentActions.suggest("-", true));
        assertTrue(SilentActions.suggest("-S", true));
        assertFalse(SilentActions.suggest("-", false), "no permission, no suggestion");
        assertFalse(SilentActions.suggest("", true), "an empty word suggests player names, not the flag");
        assertFalse(SilentActions.suggest("-x", true));
    }

    @Test
    void noticeFollowsTheFlagTheBypassAndTheSetting() {
        assertEquals(PLAIN, SilentActions.notice(true, true, false, true), "acting on yourself never changes");
        assertEquals(PLAIN, SilentActions.notice(false, false, false, false));
        assertEquals(NAMED, SilentActions.notice(false, false, false, true));
        assertEquals(NONE, SilentActions.notice(false, true, false, false));
        assertEquals(NONE, SilentActions.notice(false, true, false, true));
        assertEquals(NAMED, SilentActions.notice(false, true, true, false), "bypass still sees who did it");
    }

    @Test
    void staffIsAppendedToTheReplacements() {
        assertArrayEquals(new String[]{"{mode}", "creative", "{staff}", "Alex"},
                SilentActions.withStaff("Alex", "{mode}", "creative"));
        assertArrayEquals(new String[]{"{staff}", "Console"}, SilentActions.withStaff(null));
        assertTrue(SilentActions.accepts("Feed"));
        assertFalse(SilentActions.accepts("msg"), "free-text commands never lose an -s word");
        assertEquals("player.feed-by", SilentActions.namedKey("player.feed"));
    }
}
