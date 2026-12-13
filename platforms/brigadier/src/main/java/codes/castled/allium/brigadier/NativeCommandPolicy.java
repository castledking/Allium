package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeUsageTable;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Each dispatcher owns its policy. The Java 8 loaders learn aliases from live registrations. */
final class NativeCommandPolicy {
    private final Map<String, Family> families = new LinkedHashMap<String, Family>();
    private final Set<String> startup;
    private Set<String> current;

    NativeCommandPolicy(NativeConfig config) {
        startup = current = read(config);
    }

    // Native shortcuts such as /gmc and /sun have separate builders but share their modern family.
    private static String familyName(String name) {
        NativeUsageTable.Family family = NativeUsageTable.bundled().family(name);
        return family == null ? name : family.name;
    }

    private static Set<String> read(NativeConfig config) {
        Set<String> names = new LinkedHashSet<String>();
        for (String entry : config.raw().getStringList("disabled-commands")) {
            String name = entry.trim().toLowerCase(Locale.ROOT);
            while (name.startsWith("/")) name = name.substring(1).trim();
            if (name.startsWith("allium:")) name = name.substring("allium:".length());
            if (!name.isEmpty() && name.indexOf(':') < 0) {
                names.add(name);
                names.add(familyName(name));
            }
        }
        return names;
    }

    synchronized Family register(String canonical, String... labels) {
        Family family = families.computeIfAbsent(familyName(canonical), key -> new Family());
        family.names.add(familyName(canonical));
        family.names.add(canonical);
        for (String label : labels) family.names.add(NativeCommandTree.bare(label));
        family.registered = Collections.disjoint(startup, family.names);
        family.enabled = family.registered && Collections.disjoint(current, family.names);
        return family;
    }

    /** Ownership of literal nodes can only change when Minecraft next builds its dispatcher. */
    synchronized List<String> reload(NativeConfig config) {
        current = read(config);
        List<String> restart = new ArrayList<String>();
        for (Map.Entry<String, Family> entry : families.entrySet()) {
            Family family = entry.getValue();
            boolean wanted = Collections.disjoint(current, family.names);
            family.enabled = family.registered && wanted;
            if (family.registered != wanted) restart.add(entry.getKey());
        }
        return restart;
    }

    /** Whether {@code name} (a label of Allium's, without a namespace) is off in {@code disabled-commands} now. */
    synchronized boolean disabled(String name) {
        String bare = NativeCommandTree.bare(name.toLowerCase(Locale.ROOT));
        if (current.contains(bare) || current.contains(familyName(bare))) return true;
        for (Family family : families.values()) {
            if (family.names.contains(bare)) return !family.enabled;
        }
        return false;
    }

    /** The command families {@code disabled-commands} turns off now, by name, in registration order. */
    synchronized List<String> disabledFamilies() {
        List<String> off = new ArrayList<String>();
        for (Map.Entry<String, Family> entry : families.entrySet()) {
            if (!entry.getValue().enabled) off.add(entry.getKey());
        }
        return off;
    }

    static final class Family {
        private final Set<String> names = new LinkedHashSet<String>();
        private boolean registered = true;
        private volatile boolean enabled = true;

        boolean enabled() { return enabled; }

        void requireEnabled() throws CommandSyntaxException {
            if (!enabled) throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().create();
        }

        <S> Predicate<S> requirement(Predicate<S> original) {
            return new Requirement<S>(this, original);
        }

        /** The requirement alone would miss a command parsed before a reload, e.g. a saved function. */
        <S> Command<S> guard(Command<S> original) {
            return context -> {
                requireEnabled();
                return original.run(context);
            };
        }

        <S> Command<S> override(Command<S> original, Command<S> replacement) {
            if (original == null) return guard(replacement);
            return context -> (enabled ? replacement : original).run(context);
        }
    }

    static final class Requirement<S> implements Predicate<S> {
        final Family family;
        final Predicate<S> original;

        Requirement(Family family, Predicate<S> original) {
            this.family = family;
            this.original = original;
        }

        @Override public boolean test(S source) {
            return family.enabled && original.test(source);
        }
    }
}
