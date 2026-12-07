package codes.castled.allium.addon;

import codes.castled.allium.api.ApiVersion;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class AddonVerdictTest {

    private static final ApiVersion PROVIDED = new ApiVersion(1, 0, 0);

    @Test
    void aMatchingRangeIsAccepted() {
        AddonVerdict verdict = AddonVerdict.evaluate("FunItems", "^1.0", PROVIDED, List.of());
        assertEquals(AddonVerdict.Status.ACCEPTED, verdict.status());
        assertFalse(verdict.refused());
    }

    @Test
    void aRangeThatExcludesThisApiIsRefusedWithWhatToDo() {
        AddonVerdict verdict = AddonVerdict.evaluate("FutureAddon", "^2.0", PROVIDED, List.of());
        assertEquals(AddonVerdict.Status.VERSION_MISMATCH, verdict.status());
        assertTrue(verdict.refused());
        assertTrue(verdict.message().contains("needs Allium API ^2.0 (>=2.0.0 <3.0.0)"), verdict.message());
        assertTrue(verdict.message().contains("provides API 1.0.0"), verdict.message());
        assertEquals(AddonVerdict.Status.VERSION_MISMATCH, AddonVerdict.evaluate("X", "^1.1", PROVIDED, List.of()).status());
    }

    @Test
    void shadingIsRefusedEvenWithAMatchingRange() {
        AddonVerdict verdict = AddonVerdict.evaluate("ShadedAddon", "^1.0", PROVIDED, List.of("codes.castled.allium.api.AlliumApi"));
        assertEquals(AddonVerdict.Status.SHADED_API, verdict.status());
        assertTrue(verdict.message().contains("compileOnly"), verdict.message());
    }

    @Test
    void noDeclarationIsNotAnAddonAndABadOneIsRefused() {
        assertEquals(AddonVerdict.Status.NOT_AN_ADDON, AddonVerdict.evaluate("Vault", null, PROVIDED, List.of()).status());
        assertFalse(AddonVerdict.evaluate("Vault", " ", PROVIDED, List.of()).refused());
        AddonVerdict bad = AddonVerdict.evaluate("Typo", "one point oh", PROVIDED, List.of());
        assertEquals(AddonVerdict.Status.INVALID_DECLARATION, bad.status());
        assertTrue(bad.refused());
    }

    @Test
    void wrongDirectoryIsRefusedWithActionableGuidance() {
        AddonVerdict verdict = AddonVerdict.evaluate("Curios", "^1.0", PROVIDED, List.of(), true);
        assertEquals(AddonVerdict.Status.WRONG_DIRECTORY, verdict.status());
        assertTrue(verdict.refused());
        assertTrue(verdict.message().contains("plugins/Allium/addons/"), verdict.message());
    }

    @Test
    void aPluginWhoseJarIsClosedCountsAsNotShaded() {
        // Paper closes the JAR of a plugin that failed to enable; its classloader then throws
        // IllegalStateException("zip file closed"). Allium's startup scan must not fail on it.
        ClassLoader closed = new ClassLoader(null) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) {
                throw new IllegalStateException("The plugin classloader for InteractiveChat has thrown a zip file error.",
                        new IllegalStateException("zip file closed"));
            }
        };
        assertEquals(List.of(), AlliumApiService.shadedApiClasses(closed));
        assertEquals(List.of(), AlliumApiService.shadedApiClasses(AddonVerdictTest.class.getClassLoader()), "resolves Allium's own classes");
    }

    @Test
    void thePreviousAlliumsClassesAreNotShadingButAnOwnCopyIs() throws Exception {
        // After /sm pm reload Allium, a plugin that was not reloaded can still resolve the previous
        // Allium's API classes. They differ from ours, but its own loader did not define them.
        ClassLoader withoutAllium = new ClassLoader(AddonVerdictTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("codes.castled.allium.")) throw new ClassNotFoundException(name);
                return super.loadClass(name, resolve);
            }
        };
        java.util.Set<java.net.URL> locations = new java.util.LinkedHashSet<>();
        for (Class<?> probe : AlliumApiService.API_PROBES) locations.add(probe.getProtectionDomain().getCodeSource().getLocation());
        try (java.net.URLClassLoader previousAllium = new java.net.URLClassLoader(locations.toArray(new java.net.URL[0]), withoutAllium)) {
            ClassLoader otherPlugin = new ClassLoader(withoutAllium) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    return name.startsWith("codes.castled.allium.") ? previousAllium.loadClass(name) : super.loadClass(name, resolve);
                }
            };
            assertNotSame(AlliumApiService.API_PROBES.get(0), Class.forName(AlliumApiService.API_PROBES.get(0).getName(), false, otherPlugin));
            assertEquals(List.of(), AlliumApiService.shadedApiClasses(otherPlugin));
            assertEquals(AlliumApiService.API_PROBES.size(), AlliumApiService.shadedApiClasses(previousAllium).size(),
                    "a loader that defines its own copy has shaded them");
        }
    }

    @Test
    void theProvidedApiVersionMatchesTheBuildsApiVersion() throws Exception {
        Properties gradle = new Properties();
        try (var in = Files.newInputStream(Path.of("gradle.properties"))) {
            gradle.load(in);
        }
        assertEquals(ApiVersion.parse(gradle.getProperty("alliumApiVersion")), AlliumApiService.API_VERSION,
                "alliumApiVersion in gradle.properties names the API jar; AlliumApiService.API_VERSION is what addons are checked against");
    }
}
