package codes.castled.allium.condition;

import codes.castled.allium.PluginStart;
import codes.castled.allium.api.AddonConditions;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;

/** {@link AddonConditions} for addons: {@link Condition} with {@link BukkitConditionContext}. */
public final class AlliumConditions implements AddonConditions {

    private final PluginStart plugin;

    public AlliumConditions(PluginStart plugin) {
        this.plugin = plugin;
    }

    @Override
    public PlayerCondition parse(String source, Map<String, Check> checks) {
        Map<String, Check> named = new HashMap<>();
        checks.forEach((name, check) -> named.put(name.toLowerCase(Locale.ROOT), check));
        Condition condition = Condition.parse(source, new Condition.Checks() {
            @Override
            public boolean has(String name) {
                return named.containsKey(name);
            }

            @Override
            public void validate(String name, String argument) {
                named.get(name).validate(argument);
            }
        });
        Map<String, BiPredicate<Player, String>> custom = new HashMap<>();
        named.forEach((name, check) -> custom.put(name, check::test));
        Map<String, BiPredicate<Player, String>> frozen = Map.copyOf(custom);
        return new PlayerCondition() {
            @Override
            public String source() {
                return condition.source();
            }

            @Override
            public boolean relational() {
                return condition.relational();
            }

            @Override
            public boolean test(Player subject, @Nullable Player viewer) {
                return condition == Condition.ALWAYS
                        || condition.test(new BukkitConditionContext(plugin, subject, viewer, frozen));
            }

            @Override
            public String toString() {
                return condition.source();
            }
        };
    }
}
