package codes.castled.allium.text;

import codes.castled.allium.PluginStart;
import codes.castled.allium.animation.FrameAnimations;
import codes.castled.allium.placeholder.PlayerPlaceholders;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Animated text that stays on a player's screen, such as the AFK action bar. One clock ticks every
 * {@value #FRAME_MS} ms for every animated target, and only while there is one. Each tick draws the
 * text as it looks at that moment ({@code {animation:<name>}} frames from {@code animations.yml},
 * the animated tags in {@link AnimatedColors}) and sends it only when it changed. Placeholders are
 * filled at most once a second, on the player's own thread.
 */
public final class TextAnimator {

    /** Where the text is shown. */
    public enum Slot { ACTION_BAR }

    public static final String FILE = "animations.yml";
    static final long FRAME_MS = AnimatedColors.FRAME_MS;
    static final long PLACEHOLDER_REFRESH_MS = 1000;
    /** The client fades an action bar after about three seconds, so a still one is sent again before. */
    static final long ACTION_BAR_REFRESH_MS = 2000;

    private final PluginStart plugin;
    private final LongSupplier clock;
    private final Map<UUID, Map<Slot, Target>> targets = new ConcurrentHashMap<>();
    private volatile FrameAnimations animations = FrameAnimations.NONE;
    private TaskHandle task = TaskHandle.NONE;
    private boolean stopped;

    private static final class Target {
        final Player player;
        final Slot slot;
        final String template;
        volatile String filled;
        volatile String filledFrom;
        volatile long filledAt = Long.MIN_VALUE;
        volatile boolean filling;
        volatile String lastSent;
        volatile long lastSentAt;

        Target(Player player, Slot slot, String template) {
            this.player = player;
            this.slot = slot;
            this.template = template;
        }
    }

    public TextAnimator(PluginStart plugin) {
        this(plugin, System::currentTimeMillis);
    }

    TextAnimator(PluginStart plugin, LongSupplier clock) {
        this.plugin = plugin;
        this.clock = clock;
    }

    public void start() {
        File file = new File(plugin.getDataFolder(), FILE);
        if (!file.exists()) {
            try {
                plugin.saveResource(FILE, false);
            } catch (IllegalArgumentException | NullPointerException missing) {
                // A build without the bundled file still runs, with no animations.
            }
        }
        animations = read(file, plugin.logger()::warning);
    }

    /** Reads {@code animations.yml} for {@code /allium reload}; apply it with {@link #install}. */
    public FrameAnimations prepare(Consumer<String> warn) {
        return read(new File(plugin.getDataFolder(), FILE), warn);
    }

    public void install(FrameAnimations next) {
        animations = next;
    }

    public FrameAnimations animations() {
        return animations;
    }

    static FrameAnimations read(File file, Consumer<String> warn) {
        if (!file.isFile()) return FrameAnimations.NONE;
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (Exception unreadable) {
            warn.accept(FILE + " could not be read (" + unreadable.getMessage() + "); no animations until it is fixed");
            return FrameAnimations.NONE;
        }
        return FrameAnimations.read(plain(yaml), warn);
    }

    /** The YAML as plain maps and lists, as {@link FrameAnimations#read} takes it. */
    private static Map<String, Object> plain(ConfigurationSection section) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            Object value = section.get(key);
            values.put(key, value instanceof ConfigurationSection nested ? plain(nested) : value);
        }
        return values;
    }

    /**
     * Shows {@code template} in {@code slot} until {@link #clear}; it replaces what the slot showed.
     * Call it on the player's thread.
     */
    public void show(Player player, Slot slot, String template) {
        Target target = new Target(player, slot, template);
        targets.computeIfAbsent(player.getUniqueId(), id -> new ConcurrentHashMap<>()).put(slot, target);
        fill(target, animations.expand(template, clock.getAsLong()), clock.getAsLong());
        ensureRunning();
        draw(target, clock.getAsLong(), new HashMap<>());
    }

    /** Stops showing {@code slot} and clears it from the player's screen. */
    public void clear(Player player, Slot slot) {
        Map<Slot, Target> slots = targets.get(player.getUniqueId());
        Target removed = slots == null ? null : slots.remove(slot);
        if (slots != null && slots.isEmpty()) targets.remove(player.getUniqueId(), slots);
        if (removed != null && removed.lastSent != null && player.isOnline() && slot == Slot.ACTION_BAR) {
            TextSender.clearActionBar(player);
        }
    }

    /** Drops everything shown to a player who left. */
    public void forget(UUID player) {
        targets.remove(player);
    }

    public boolean showing(Player player, Slot slot) {
        Map<Slot, Target> slots = targets.get(player.getUniqueId());
        return slots != null && slots.containsKey(slot);
    }

    public synchronized void stop() {
        stopped = true;
        task.cancel();
        task = TaskHandle.NONE;
        targets.clear();
    }

    private synchronized void ensureRunning() {
        if (stopped || task != TaskHandle.NONE) return;
        task = plugin.getScheduler().repeatOnServer(this::tick, FRAME_MS, FRAME_MS);
    }

    /** One frame for every target. False stops the clock once nothing is left to animate. */
    boolean tick() {
        long now = clock.getAsLong();
        Map<String, FormattedText> frame = new HashMap<>();
        for (Map.Entry<UUID, Map<Slot, Target>> entry : targets.entrySet()) {
            for (Target target : entry.getValue().values()) {
                if (!target.player.isOnline()) {
                    entry.getValue().remove(target.slot, target);
                    continue;
                }
                String expanded = animations.expand(target.template, now);
                if (!expanded.equals(target.filledFrom) || now - target.filledAt >= PLACEHOLDER_REFRESH_MS) {
                    if (BukkitServerThread.isFolia()) refillOnOwner(target, expanded, now);
                    else fill(target, expanded, now);
                }
                draw(target, now, frame);
            }
            if (entry.getValue().isEmpty()) targets.remove(entry.getKey(), entry.getValue());
        }
        synchronized (this) {
            if (stopped || targets.isEmpty()) {
                task = TaskHandle.NONE;
                return false;
            }
            return true;
        }
    }

    private void refillOnOwner(Target target, String expanded, long now) {
        if (target.filling) return;
        target.filling = true;
        BukkitServerThread.onOwner(plugin, plugin.getScheduler(), target.player, () -> {
            try {
                if (target.player.isOnline()) fill(target, expanded, now);
            } finally {
                target.filling = false;
            }
        });
    }

    private void fill(Target target, String expanded, long now) {
        String text = expanded.replace("{player}", target.player.getName());
        target.filled = PlayerPlaceholders.fill(plugin, target.player, text);
        target.filledFrom = expanded;
        target.filledAt = now;
    }

    /** Sends the target's text as it looks {@code now}, when that differs from what it last sent. */
    private void draw(Target target, long now, Map<String, FormattedText> frame) {
        String text = target.filled;
        if (text == null) return;
        FormattedText formatted = frame.computeIfAbsent(text, source -> TextFormatter.parse(source, now));
        String rendered = formatted.toLegacy();
        if (rendered.equals(target.lastSent) && now - target.lastSentAt < ACTION_BAR_REFRESH_MS) return;
        target.lastSent = rendered;
        target.lastSentAt = now;
        TextSender.sendActionBar(target.player, formatted);
    }
}
