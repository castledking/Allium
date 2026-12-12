package codes.castled.allium.text;

import codes.castled.allium.portable.ConfigLayout;
import codes.castled.allium.PluginStart;
import codes.castled.allium.animation.FrameAnimations;
import codes.castled.allium.placeholder.PlayerPlaceholders;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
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
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;

/**
 * Animated text that stays on a player's screen, such as the AFK action bar and the teleport warmup
 * boss bar. One clock ticks every
 * {@value #FRAME_MS} ms for every animated target, and only while there is one. Each tick draws the
 * text as it looks at that moment ({@code {animation:<name>}} frames from {@code animations.yml},
 * the animated tags in {@link AnimatedColors}) and sends it only when it changed. Placeholders are
 * filled at most once a second, on the player's own thread. A player has one action bar and any
 * number of boss bars, each under its own id.
 */
public final class TextAnimator {

    /** Where the text is shown. */
    public enum Slot { ACTION_BAR }

    /** A boss bar's colour, style and how full it is; {@code progress} is read every frame and kept within 0 to 1. */
    public record Bar(BarColor color, BarStyle style, DoubleSupplier progress) {}

    public static final String FILE = "animations.yml";
    static final long FRAME_MS = AnimatedColors.FRAME_MS;
    static final long PLACEHOLDER_REFRESH_MS = 1000;
    /** The client fades an action bar after about three seconds, so a still one is sent again before. */
    static final long ACTION_BAR_REFRESH_MS = 2000;
    /** A boss bar is sent a new fill only when it moved by at least this much. */
    static final double PROGRESS_STEP = 0.002;
    private static final String ACTION_BAR_KEY = "actionbar";
    /** Action bar text shown over the slot's own until it ends; the newest one shows. */
    private static final String OVERLAY_KEY = "actionbar:";
    private static final String BOSS_BAR_KEY = "bossbar:";

    private final PluginStart plugin;
    private final LongSupplier clock;
    private final Map<UUID, Map<String, Target>> targets = new ConcurrentHashMap<>();
    private volatile FrameAnimations animations = FrameAnimations.NONE;
    private TaskHandle task = TaskHandle.NONE;
    private boolean stopped;

    private static final class Target {
        final Player player;
        final String key;
        final String template;
        /** Null for the action bar. */
        final Bar look;
        final BossBar bossBar;
        /** When an overlay ends (clock time); {@link Long#MAX_VALUE} for everything else. */
        final long until;
        final long shownAt;
        volatile String filled;
        volatile String filledFrom;
        volatile long filledAt = Long.MIN_VALUE;
        volatile boolean filling;
        volatile boolean drawing;
        volatile String lastSent;
        volatile long lastSentAt;
        volatile double lastProgress = -1;

        Target(Player player, String key, String template, Bar look, BossBar bossBar) {
            this(player, key, template, look, bossBar, Long.MAX_VALUE, 0);
        }

        Target(Player player, String key, String template, Bar look, BossBar bossBar, long until, long shownAt) {
            this.player = player;
            this.key = key;
            this.template = template;
            this.look = look;
            this.bossBar = bossBar;
            this.until = until;
            this.shownAt = shownAt;
        }

        boolean actionBar() {
            return bossBar == null;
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
        File file = ConfigLayout.featureFile(plugin.getDataFolder().toPath(), FILE).toFile();
        if (!file.exists()) {
            try {
                plugin.saveResource(ConfigLayout.path(FILE), false);
            } catch (IllegalArgumentException | NullPointerException missing) {
                // A build without the bundled file still runs, with no animations.
            }
        }
        animations = read(file, plugin.logger()::warning);
    }

    /** Reads {@code animations.yml} for {@code /allium reload}; apply it with {@link #install}. */
    public FrameAnimations prepare(Consumer<String> warn) {
        return read(ConfigLayout.featureFile(plugin.getDataFolder().toPath(), FILE).toFile(), warn);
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
        Target target = new Target(player, ACTION_BAR_KEY, template, null, null);
        targets.computeIfAbsent(player.getUniqueId(), id -> new ConcurrentHashMap<>()).put(target.key, target);
        fill(target, animations.expand(template, clock.getAsLong()), clock.getAsLong());
        ensureRunning();
        // Under an overlay it waits, and shows again when the overlay ends.
        if (activeActionBar(player.getUniqueId()) == target) draw(target, clock.getAsLong(), new HashMap<>());
    }

    /** Stops showing {@code slot} and clears it from the player's screen, unless an overlay is showing there. */
    public void clear(Player player, Slot slot) {
        Target removed = remove(player.getUniqueId(), ACTION_BAR_KEY);
        if (removed != null && removed.lastSent != null && player.isOnline() && activeActionBar(player.getUniqueId()) == null) {
            TextSender.clearActionBar(player);
        }
    }

    /**
     * Shows {@code template} in the action bar over the slot's own text (such as the AFK bar) until
     * {@code untilMillis} on this animator's clock, or {@link #clearOverlay}. The slot's text comes back
     * when it ends. Showing the same {@code id} again replaces it. Call it on the player's thread.
     */
    public void showOverlay(Player player, String id, String template, long untilMillis) {
        long now = clock.getAsLong();
        Target target = new Target(player, OVERLAY_KEY + id, template, null, null, untilMillis, now);
        targets.computeIfAbsent(player.getUniqueId(), uuid -> new ConcurrentHashMap<>()).put(target.key, target);
        fill(target, animations.expand(template, now), now);
        ensureRunning();
        draw(target, now, new HashMap<>());
    }

    /** Ends the overlay {@code id}: what it covered shows again, or the action bar clears. */
    public void clearOverlay(Player player, String id) {
        Target removed = remove(player.getUniqueId(), OVERLAY_KEY + id);
        if (removed != null) uncovered(player, removed);
    }

    public boolean showingOverlay(Player player, String id) {
        return target(player.getUniqueId(), OVERLAY_KEY + id) != null;
    }

    /** The current clock time, for {@link #showOverlay}'s end. */
    public long now() {
        return clock.getAsLong();
    }

    /** After {@code ended} left the action bar: show what is now on top at once, or clear the bar. */
    private void uncovered(Player player, Target ended) {
        if (!player.isOnline()) return;
        Target next = activeActionBar(player.getUniqueId());
        if (next != null) {
            next.lastSent = null;
            draw(next, clock.getAsLong(), new HashMap<>());
        } else if (ended.lastSent != null) {
            TextSender.clearActionBar(player);
        }
    }

    /** The action bar text a player sees: the newest overlay, else the slot's own. */
    private Target activeActionBar(UUID player) {
        Map<String, Target> slots = targets.get(player);
        if (slots == null) return null;
        Target active = null;
        for (Target target : slots.values()) {
            if (!target.actionBar() || target.key.equals(ACTION_BAR_KEY)) continue;
            if (active == null || target.shownAt >= active.shownAt) active = target;
        }
        return active != null ? active : slots.get(ACTION_BAR_KEY);
    }

    public boolean showing(Player player, Slot slot) {
        return target(player.getUniqueId(), ACTION_BAR_KEY) != null;
    }

    /**
     * Shows a boss bar with {@code template} until {@link #clearBar}. Showing the same {@code id} again
     * changes its text and look but keeps the bar on screen. Call it on the player's thread.
     */
    public void showBar(Player player, String id, String template, Bar look) {
        String key = BOSS_BAR_KEY + id;
        Map<String, Target> slots = targets.computeIfAbsent(player.getUniqueId(), uuid -> new ConcurrentHashMap<>());
        Target previous = slots.get(key);
        boolean reuse = previous != null && previous.player == player;
        BossBar bossBar = reuse ? previous.bossBar : plugin.getServer().createBossBar("", look.color(), look.style());
        if (reuse) {
            if (bossBar.getColor() != look.color()) bossBar.setColor(look.color());
            if (bossBar.getStyle() != look.style()) bossBar.setStyle(look.style());
        } else if (previous != null) {
            previous.bossBar.removeAll();
        }
        Target target = new Target(player, key, template, look, bossBar);
        if (reuse) {
            target.lastSent = previous.lastSent;
            target.lastProgress = previous.lastProgress;
        }
        slots.put(key, target);
        long now = clock.getAsLong();
        fill(target, animations.expand(template, now), now);
        draw(target, now, new HashMap<>());
        // Added once its text and fill are set, so the player never sees an empty bar.
        if (!reuse) bossBar.addPlayer(player);
        ensureRunning();
    }

    /** Stops showing the boss bar {@code id} and takes it off the player's screen. */
    public void clearBar(Player player, String id) {
        Target removed = remove(player.getUniqueId(), BOSS_BAR_KEY + id);
        if (removed != null) removed.bossBar.removeAll();
    }

    public boolean showingBar(Player player, String id) {
        return target(player.getUniqueId(), BOSS_BAR_KEY + id) != null;
    }

    /** Drops everything shown to a player who left. */
    public void forget(UUID player) {
        Map<String, Target> slots = targets.remove(player);
        if (slots != null) slots.values().forEach(TextAnimator::hide);
    }

    public synchronized void stop() {
        stopped = true;
        task.cancel();
        task = TaskHandle.NONE;
        // A boss bar stays on the client until it is removed, so a disabled Allium takes its bars with it.
        for (Map<String, Target> slots : targets.values()) slots.values().forEach(TextAnimator::hide);
        targets.clear();
    }

    private Target target(UUID player, String key) {
        Map<String, Target> slots = targets.get(player);
        return slots == null ? null : slots.get(key);
    }

    private Target remove(UUID player, String key) {
        Map<String, Target> slots = targets.get(player);
        Target removed = slots == null ? null : slots.remove(key);
        if (slots != null && slots.isEmpty()) targets.remove(player, slots);
        return removed;
    }

    private static void hide(Target target) {
        if (target.bossBar != null) target.bossBar.removeAll();
    }

    private synchronized void ensureRunning() {
        if (stopped || task != TaskHandle.NONE) return;
        task = plugin.getScheduler().repeatOnServer(this::tick, FRAME_MS, FRAME_MS);
    }

    /** One frame for every target. False stops the clock once nothing is left to animate. */
    boolean tick() {
        long now = clock.getAsLong();
        Map<String, FormattedText> frame = new HashMap<>();
        for (Map.Entry<UUID, Map<String, Target>> entry : targets.entrySet()) {
            for (Target target : entry.getValue().values()) {
                if (!target.player.isOnline()) {
                    if (entry.getValue().remove(target.key, target)) hide(target);
                    continue;
                }
                if (target.until <= now) {
                    if (entry.getValue().remove(target.key, target)) {
                        if (BukkitServerThread.isFolia()) BukkitServerThread.onOwner(plugin, plugin.getScheduler(), target.player, () -> uncovered(target.player, target));
                        else uncovered(target.player, target);
                    }
                    continue;
                }
                if (target.actionBar() && activeActionBar(entry.getKey()) != target) continue;
                String expanded = animations.expand(target.template, now);
                boolean refill = !expanded.equals(target.filledFrom) || now - target.filledAt >= PLACEHOLDER_REFRESH_MS;
                if (BukkitServerThread.isFolia() && target.bossBar != null) {
                    // A boss bar is changed only on its player's thread, where it is also shown and cleared.
                    drawOnOwner(target, refill ? expanded : null, now);
                    continue;
                }
                if (refill) {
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

    private void drawOnOwner(Target target, String expanded, long now) {
        if (target.drawing) return;
        target.drawing = true;
        BukkitServerThread.onOwner(plugin, plugin.getScheduler(), target.player, () -> {
            try {
                if (!target.player.isOnline()) return;
                if (expanded != null) fill(target, expanded, now);
                draw(target, now, new HashMap<>());
            } finally {
                target.drawing = false;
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
        if (target.bossBar != null) {
            drawBar(target, rendered);
            return;
        }
        if (rendered.equals(target.lastSent) && now - target.lastSentAt < ACTION_BAR_REFRESH_MS) return;
        target.lastSent = rendered;
        target.lastSentAt = now;
        TextSender.sendActionBar(target.player, formatted);
    }

    private void drawBar(Target target, String rendered) {
        // A draw queued on the player's thread may run after the bar was cleared or shown again.
        if (target(target.player.getUniqueId(), target.key) != target) return;
        if (!rendered.equals(target.lastSent)) {
            target.bossBar.setTitle(rendered);
            target.lastSent = rendered;
        }
        double progress = progress(target.look);
        if (target.lastProgress < 0 || Math.abs(progress - target.lastProgress) >= PROGRESS_STEP
                || (progress != target.lastProgress && (progress == 0 || progress == 1))) {
            target.bossBar.setProgress(progress);
            target.lastProgress = progress;
        }
    }

    static double progress(Bar look) {
        double value;
        try {
            value = look.progress().getAsDouble();
        } catch (RuntimeException broken) {
            return 1;
        }
        if (!Double.isFinite(value)) return 1;
        return Math.max(0, Math.min(1, value));
    }
}
