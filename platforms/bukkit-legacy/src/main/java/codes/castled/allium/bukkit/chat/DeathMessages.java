package codes.castled.allium.bukkit.chat;

import codes.castled.allium.condition.Condition;
import codes.castled.allium.condition.ConditionContext;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Changes the existing Bukkit death message so the server still controls its audience. */
public final class DeathMessages implements Listener {
    public static final String SILENT = "allium.silentdeath";
    private static final String PATH = "chat.death-messages";
    private static final String DEFAULT = "default";
    private static final Pattern TOKEN = Pattern.compile("\\{(player|killer|world|cause)}");
    private final Function<Player, ConditionContext> context;
    private final Function<String, String> color;
    private final Consumer<String> warn;
    private volatile Settings settings = new Settings();

    public DeathMessages(Function<Player, ConditionContext> context, Function<String, String> color, Consumer<String> warn) {
        this.context = context;
        this.color = color;
        this.warn = warn;
    }

    /** Reads a complete replacement for use by the platform's configuration reload. */
    public Runnable prepare(ConfigurationSection root) {
        Settings next = new Settings();
        ConfigurationSection config = root.getConfigurationSection(PATH);
        if (config != null && config.getBoolean("enabled", false)) {
            next.messages.putAll(templates(config.getConfigurationSection("messages"), PATH + ".messages"));
            ConfigurationSection rules = config.getConfigurationSection("rules");
            if (rules != null) {
                for (String id : rules.getKeys(false)) {
                    ConfigurationSection section = rules.getConfigurationSection(id);
                    if (section == null) {
                        warn.accept(PATH + ".rules." + id + ": expected a rule section");
                        continue;
                    }
                    try {
                        Object when = section.get("when");
                        if (when != null && !(when instanceof String)) throw new IllegalArgumentException("expected condition text");
                        Condition condition = Condition.parse((String) when);
                        Map<String, List<String>> texts = templates(section.getConfigurationSection("messages"),
                                PATH + ".rules." + id + ".messages");
                        if (!texts.isEmpty()) next.rules.add(new Rule(condition, texts));
                    } catch (IllegalArgumentException invalid) {
                        warn.accept(PATH + ".rules." + id + ".when: " + invalid.getMessage());
                    }
                }
            }
        }
        return () -> settings = next;
    }

    private Map<String, List<String>> templates(ConfigurationSection section, String path) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (section == null) return result;
        for (String key : section.getKeys(false)) {
            String cause = normalize(key);
            List<String> lines = new ArrayList<>();
            Object value = section.get(key);
            List<?> candidates = value instanceof List<?> ? (List<?>) value : Arrays.asList(value);
            for (Object candidate : candidates) {
                if (candidate instanceof String && !((String) candidate).trim().isEmpty()) lines.add((String) candidate);
            }
            if (lines.isEmpty()) {
                warn.accept(path + "." + key + ": expected nonempty message text");
            } else {
                result.put(cause, lines);
            }
        }
        return result;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        String original = event.getDeathMessage();
        if (original == null || original.isEmpty()) return;
        Player player = event.getEntity();
        if (player.hasPermission(SILENT)) {
            event.setDeathMessage(null);
            return;
        }
        Settings current = settings;
        if (current.messages.isEmpty() && current.rules.isEmpty()) return;
        EntityDamageEvent damage = player.getLastDamageCause();
        String cause = damage == null ? "unknown" : normalize(damage.getCause().name());
        List<String> selected = select(current, player, cause);
        if (selected == null) return;
        String template = selected.get(ThreadLocalRandom.current().nextInt(selected.size()));
        event.setDeathMessage(render(template, player, cause));
    }

    private List<String> select(Settings current, Player player, String cause) {
        ConditionContext facts = null;
        for (Rule rule : current.rules) {
            List<String> candidates = forCause(rule.messages, cause);
            if (candidates == null) continue;
            if (rule.condition == Condition.ALWAYS) return candidates;
            if (facts == null) facts = context.apply(player);
            if (rule.condition.test(facts)) return candidates;
        }
        return forCause(current.messages, cause);
    }

    private String render(String template, Player player, String cause) {
        Matcher tokens = TOKEN.matcher(color.apply(template));
        StringBuffer message = new StringBuffer();
        while (tokens.find()) {
            String value;
            switch (tokens.group(1)) {
                case "player": value = player.getName(); break;
                case "killer":
                    Player killer = player.getKiller();
                    value = killer == null ? "" : killer.getName();
                    break;
                case "world": value = player.getWorld().getName(); break;
                default: value = cause;
            }
            tokens.appendReplacement(message, Matcher.quoteReplacement(value));
        }
        return tokens.appendTail(message).toString();
    }

    private static String normalize(String cause) {
        return cause.toLowerCase(Locale.ROOT).replace('-', '_');
    }

    private static List<String> forCause(Map<String, List<String>> messages, String cause) {
        List<String> exact = messages.get(cause);
        return exact == null ? messages.get(DEFAULT) : exact;
    }

    private static final class Settings {
        final Map<String, List<String>> messages = new LinkedHashMap<>();
        final List<Rule> rules = new ArrayList<>();
    }

    private static final class Rule {
        final Condition condition;
        final Map<String, List<String>> messages;

        Rule(Condition condition, Map<String, List<String>> messages) {
            this.condition = condition;
            this.messages = messages;
        }
    }
}
