package codes.castled.allium.hide;

import codes.castled.allium.hide.HidePermissionResolver.Decision;
import codes.castled.allium.hide.HidePermissionResolver.Source;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** {@code /core debug hide}: commands Hide cannot find a permission for, once each, and what Hide refuses. */
class HideDebugTest {

    private final AtomicBoolean on = new AtomicBoolean(true);
    private final List<String> lines = new ArrayList<>();
    private final HideDebug debug = new HideDebug(on::get, lines::add);

    @Test
    void aCommandWithNoPermissionIsReportedOnceWithTheFix() {
        Object settings = new Object();
        Decision unknown = new Decision(true, Source.UNKNOWN, null, "warp");
        debug.unnamed(settings, "Steve", unknown, "essentialsx");
        debug.unnamed(settings, "Alex", unknown, "essentialsx");

        assertEquals(1, lines.size(), "once per command");
        assertEquals("/warp (essentialsx) names no permission Allium can find, so Hide cannot hide it by permission and leaves "
                + "the check to the command; Steve ran it. If it has a permission, tell Hide: /core hide fix warp <permission>", lines.get(0));
    }

    @Test
    void aCommandThatChecksWithoutNamingAPermissionIsReportedToo() {
        debug.unnamed(new Object(), "Steve", new Decision(false, Source.BRIGADIER, null, "tpa"), null);
        assertEquals("/tpa checks who may use it (brigadier) but names no permission, so Hide groups and /help cannot show one; "
                + "Steve ran it. If it has a permission, tell Hide: /core hide fix tpa <permission>", lines.get(0));
    }

    @Test
    void aNamedPermissionOrDebugOffIsNotReported() {
        Object settings = new Object();
        debug.unnamed(settings, "Steve", new Decision(true, Source.BUKKIT, "essentials.warp", "warp"), "essentialsx");
        debug.unnamed(settings, "Steve", new Decision(true, Source.OVERRIDE, "my.warp", "warp"), "essentialsx");
        on.set(false);
        debug.unnamed(settings, "Steve", new Decision(true, Source.UNKNOWN, null, "warp"), "essentialsx");
        debug.refused("Steve", "fly", "no essentials.fly (bukkit)");
        assertEquals(List.of(), lines);
    }

    @Test
    void anAlliumCommandWithoutARootPermissionDoesNotNeedAFix() {
        debug.unnamed(new Object(), "Steve", new Decision(true, Source.ALLIUM, null, "ar"), "allium");
        assertEquals(List.of(), lines);
    }

    @Test
    void newSettingsReportAgain() {
        Decision unknown = new Decision(true, Source.UNKNOWN, null, "warp");
        debug.unnamed(new Object(), "Steve", unknown, null);
        debug.unnamed(new Object(), "Steve", unknown, null);
        assertEquals(2, lines.size(), "a reload or a fix forgets what was reported");
    }

    @Test
    void refusalsSayWhy() {
        debug.refused("Steve", "fly", HideDebug.deniedBy(new Decision(false, Source.LUCKPERMS, "essentials.fly", "fly")));
        debug.refused("Steve", "tpa", HideDebug.deniedBy(new Decision(false, Source.BRIGADIER, null, "tpa")));
        assertEquals(List.of("Refused /fly for Steve: no essentials.fly (luckperms).",
                "Refused /tpa for Steve: the command's own check said no (brigadier)."), lines);
    }
}
