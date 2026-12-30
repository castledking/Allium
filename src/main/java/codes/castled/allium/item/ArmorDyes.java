package codes.castled.allium.item;

import codes.castled.allium.PluginStart;
import codes.castled.allium.compat.HealthCompatProvider;
import codes.castled.allium.scheduler.BukkitServerThread;
import codes.castled.allium.scheduler.TaskHandle;
import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Dyes leather armor and updates marked equipment on the player's server thread. */
public final class ArmorDyes implements AutoCloseable {
    static final NamespacedKey MODE_KEY = new NamespacedKey("allium", "armor_dye");
    private static final long UPDATE_MILLIS = 100;
    private static final int FULL_SCAN_FRAMES = 5;
    private static final long RAINBOW_MILLIS = 6_000;
    private static final Pattern HEX = Pattern.compile("[0-9a-f]{6}");
    private static final Pattern RGB = Pattern.compile("[0-9]{1,3},[0-9]{1,3},[0-9]{1,3}");
    private static final List<EquipmentSlot> SLOTS = List.of(EquipmentSlot.HAND, EquipmentSlot.OFF_HAND,
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET);

    public enum Mode {
        COLOR, RANDOM, CLEAR, RAINBOW, DAY, BIOME, HEALTH;

        boolean animated() {
            return this == RAINBOW || this == DAY || this == BIOME || this == HEALTH;
        }

        String label() {
            return name().toLowerCase(Locale.ROOT);
        }

        static @Nullable Mode animation(@Nullable String value) {
            if (value == null) return null;
            return switch (value) {
                case "rainbow" -> RAINBOW;
                case "day" -> DAY;
                case "biome" -> BIOME;
                case "health" -> HEALTH;
                default -> null;
            };
        }
    }

    public record Selection(Mode mode, @Nullable Color color) {}
    public record Change(List<Material> materials, String style) {}

    public static final List<String> SUGGESTIONS = Stream.concat(
            Arrays.stream(DyeColor.values()).map(color -> color.name().toLowerCase(Locale.ROOT)),
            Arrays.stream(Mode.values()).filter(mode -> mode != Mode.COLOR).map(Mode::label)).sorted().toList();

    private final PluginStart plugin;
    private final Set<Player> rainbowPlayers = ConcurrentHashMap.newKeySet();
    private TaskHandle timer = TaskHandle.NONE;
    private int frame;
    private volatile boolean active;

    public ArmorDyes(PluginStart plugin) {
        this.plugin = plugin;
    }

    public void start() {
        active = true;
        timer = plugin.getScheduler().repeatOnServer(() -> {
            // Discover new equipment twice a second. Only players wearing or holding a rainbow
            // piece need the intervening frames.
            boolean scanAll = frame == 0;
            frame = (frame + 1) % FULL_SCAN_FRAMES;
            long now = System.currentTimeMillis();
            var players = scanAll ? plugin.getServer().getOnlinePlayers() : rainbowPlayers;
            for (Player player : players) {
                if (!player.isOnline()) {
                    rainbowPlayers.remove(player);
                    continue;
                }
                BukkitServerThread.onOwner(plugin, plugin.getScheduler(), player, () -> {
                    if (active && player.isOnline()) update(player, now, scanAll);
                });
            }
            return active;
        }, UPDATE_MILLIS, UPDATE_MILLIS);
    }

    @Override
    public void close() {
        active = false;
        timer.cancel();
        rainbowPlayers.clear();
    }

    /** Dyes the main hand item or the equipped leather armor. Call on the player's owning thread. */
    public @Nullable Change apply(Player player, Selection selection) {
        PlayerInventory inventory = player.getInventory();
        Mode mode = selection.mode();
        Color color = switch (mode) {
            case COLOR -> selection.color();
            case CLEAR -> null;
            case RANDOM -> Color.fromRGB(ThreadLocalRandom.current().nextInt(0x1000000));
            case RAINBOW, DAY, BIOME, HEALTH -> render(mode, player, System.currentTimeMillis());
        };
        List<Material> materials = new ArrayList<>();
        for (EquipmentSlot slot : SLOTS) {
            if (slot == EquipmentSlot.OFF_HAND) continue;
            ItemStack item = inventory.getItem(slot);
            LeatherArmorMeta meta = leatherMeta(item);
            if (meta == null) continue;
            if (paint(item, meta, mode, color)) {
                inventory.setItem(slot, item);
                materials.add(item.getType());
            }
            if (slot == EquipmentSlot.HAND) break;
        }
        if (materials.isEmpty()) return null;
        if (mode == Mode.RAINBOW) rainbowPlayers.add(player);

        String label = mode.animated() || color == null ? mode.label()
                : String.format(Locale.ROOT, "#%06X", color.asRGB());
        return new Change(List.copyOf(materials), label);
    }

    static boolean paint(ItemStack item, LeatherArmorMeta meta, Mode mode, @Nullable Color color) {
        var data = meta.getPersistentDataContainer();
        if (mode.animated()) {
            data.set(MODE_KEY, PersistentDataType.STRING, mode.label());
        } else {
            data.remove(MODE_KEY);
        }
        meta.setColor(color);
        return item.setItemMeta(meta);
    }

    void update(Player player, long now, boolean scanAll) {
        // Writing a slot back mid-drag (the player is unequipping or destroying a piece
        // in the inventory screen) snaps the piece back equipped on the client, so the
        // player can never remove it. Leave the inventory alone until the click finishes.
        ItemStack cursor = player.getItemOnCursor();
        if (cursor != null && !cursor.getType().isAir()) return;
        PlayerInventory inventory = player.getInventory();
        EnumMap<Mode, Color> colors = null;
        for (EquipmentSlot slot : SLOTS) {
            ItemStack item = inventory.getItem(slot);
            LeatherArmorMeta meta = leatherMeta(item);
            if (meta == null) continue;
            var data = meta.getPersistentDataContainer();
            if (!data.has(MODE_KEY, PersistentDataType.STRING)) continue;
            Mode mode = Mode.animation(data.get(MODE_KEY, PersistentDataType.STRING));
            if (mode == null || !scanAll && mode != Mode.RAINBOW) continue;
            if (colors == null) colors = new EnumMap<>(Mode.class);
            Color color = colors.computeIfAbsent(mode, key -> render(key, player, now));
            if (!color.equals(meta.getColor())) {
                meta.setColor(color);
                if (item.setItemMeta(meta) && sameDyePiece(inventory.getItem(slot), item)) {
                    inventory.setItem(slot, item);
                }
            }
        }
        if (colors != null && colors.containsKey(Mode.RAINBOW)) rainbowPlayers.add(player);
        else rainbowPlayers.remove(player);
    }

    /**
     * Whether {@code current} (re-read from the slot) is still the piece {@code captured} was
     * read from, ignoring its dye color. Writing the captured stack back after the player has
     * unequipped or replaced it would respawn the piece in the slot.
     */
    private static boolean sameDyePiece(@Nullable ItemStack current, @Nullable ItemStack captured) {
        if (current == captured) return true;
        if (current == null || captured == null) return false;
        if (current.getType() != captured.getType() || current.getAmount() != captured.getAmount()) return false;
        LeatherArmorMeta currentMeta = leatherMeta(current);
        LeatherArmorMeta capturedMeta = leatherMeta(captured);
        if (currentMeta == null || capturedMeta == null) return current.isSimilar(captured);
        String currentMode = currentMeta.getPersistentDataContainer().get(MODE_KEY, PersistentDataType.STRING);
        String capturedMode = capturedMeta.getPersistentDataContainer().get(MODE_KEY, PersistentDataType.STRING);
        return java.util.Objects.equals(currentMode, capturedMode);
    }

    private static @Nullable LeatherArmorMeta leatherMeta(@Nullable ItemStack item) {
        if (item == null) return null;
        return switch (item.getType()) {
            case LEATHER_HELMET, LEATHER_CHESTPLATE, LEATHER_LEGGINGS, LEATHER_BOOTS ->
                    item.getItemMeta() instanceof LeatherArmorMeta meta ? meta : null;
            default -> null;
        };
    }

    private static Color render(Mode mode, Player player, long now) {
        return switch (mode) {
            case RAINBOW -> rainbow(now);
            case DAY -> daylight(player.getPlayerTime());
            case BIOME -> {
                // Biome was an enum on 1.20 and is an interface on newer Bukkit releases.
                Keyed type = player.getLocation().getBlock().getBiome();
                yield biome(type.getKey().getKey());
            }
            case HEALTH -> health(player.getHealth(), HealthCompatProvider.current().getMaxHealth(player));
            default -> throw new IllegalArgumentException("No animation for " + mode);
        };
    }

    static Color rainbow(long now) {
        float hue = Math.floorMod(now, RAINBOW_MILLIS) / (float) RAINBOW_MILLIS;
        return Color.fromRGB(java.awt.Color.HSBtoRGB(hue, 0.8F, 1.0F) & 0xFFFFFF);
    }

    static Color daylight(long time) {
        double phase = (Math.floorMod(time, 24_000L) - 6_000L) * (Math.PI / 12_000);
        return blend(0x22294F, 0xFFDB73, (Math.cos(phase) + 1) / 2);
    }

    static Color health(double health, double maximum) {
        double fraction = maximum > 0 ? Math.max(0, Math.min(1, health / maximum)) : 0;
        return fraction <= 0.5 ? blend(0xC72E2E, 0xF4CF46, fraction * 2)
                : blend(0xF4CF46, 0x4CC55C, fraction * 2 - 1);
    }

    static Color biome(String key) {
        int color = switch (key) {
            case "desert", "beach", "savanna", "savanna_plateau", "windswept_savanna" -> 0xD5BC68;
            case "badlands", "wooded_badlands", "eroded_badlands" -> 0xBB6534;
            case "swamp", "mangrove_swamp" -> 0x68773C;
            case "cherry_grove" -> 0xE9A2B5;
            case "taiga", "old_growth_pine_taiga", "old_growth_spruce_taiga" -> 0x52745D;
            case "forest", "birch_forest", "old_growth_birch_forest", "flower_forest" -> 0x548A46;
            case "dark_forest" -> 0x3B6142;
            case "meadow", "sunflower_plains" -> 0xA4B95E;
            case "pale_garden", "stony_peaks", "stony_shore" -> 0xAAA99C;
            case "snowy_plains", "snowy_slopes", "snowy_taiga", "snowy_beach", "frozen_peaks",
                    "jagged_peaks", "grove", "ice_spikes", "frozen_ocean", "deep_frozen_ocean", "frozen_river" -> 0xBEE4F5;
            case "ocean", "deep_ocean", "cold_ocean", "deep_cold_ocean", "lukewarm_ocean", "deep_lukewarm_ocean",
                    "warm_ocean", "river" -> 0x3882BA;
            case "nether_wastes", "crimson_forest", "basalt_deltas" -> 0xA63B36;
            case "warped_forest", "soul_sand_valley" -> 0x329C90;
            case "the_end", "end_highlands", "end_midlands", "small_end_islands", "end_barrens" -> 0x9B7AC4;
            case "lush_caves", "jungle", "sparse_jungle", "bamboo_jungle" -> 0x44953B;
            case "deep_dark" -> 0x235863;
            case "mushroom_fields" -> 0x93737B;
            default -> 0x76A45C;
        };
        return Color.fromRGB(color);
    }

    private static Color blend(int from, int to, double fraction) {
        Color start = Color.fromRGB(from);
        Color end = Color.fromRGB(to);
        return Color.fromRGB(lerp(start.getRed(), end.getRed(), fraction),
                lerp(start.getGreen(), end.getGreen(), fraction), lerp(start.getBlue(), end.getBlue(), fraction));
    }

    private static int lerp(int from, int to, double fraction) {
        return (int) Math.round(from + (to - from) * fraction);
    }

    public static @Nullable Selection parse(String raw) {
        String name = raw.toLowerCase(Locale.ROOT);
        Mode mode = switch (name) {
            case "random" -> Mode.RANDOM;
            case "clear" -> Mode.CLEAR;
            case "rainbow" -> Mode.RAINBOW;
            case "day" -> Mode.DAY;
            case "biome" -> Mode.BIOME;
            case "health" -> Mode.HEALTH;
            default -> Mode.COLOR;
        };
        if (mode != Mode.COLOR) return new Selection(mode, null);
        Color color = parseColor(name);
        return color == null ? null : new Selection(Mode.COLOR, color);
    }

    private static @Nullable Color parseColor(String name) {
        if (name.startsWith("<#") && name.endsWith(">")) return hexadecimal(name.substring(2, name.length() - 1));
        if (name.startsWith("&#")) return hexadecimal(name.substring(2));
        if (name.startsWith("#")) return hexadecimal(name.substring(1));
        if (HEX.matcher(name).matches()) return Color.fromRGB(Integer.parseInt(name, 16));

        if (RGB.matcher(name).matches()) {
            String[] channels = name.split(",");
            int red = Integer.parseInt(channels[0]);
            int green = Integer.parseInt(channels[1]);
            int blue = Integer.parseInt(channels[2]);
            return red <= 255 && green <= 255 && blue <= 255 ? Color.fromRGB(red, green, blue) : null;
        }

        String dyeName = name.replace('-', '_').replace("grey", "gray").toUpperCase(Locale.ROOT);
        try {
            return DyeColor.valueOf(dyeName).getColor();
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    private static @Nullable Color hexadecimal(String value) {
        return HEX.matcher(value).matches() ? Color.fromRGB(Integer.parseInt(value, 16)) : null;
    }
}
