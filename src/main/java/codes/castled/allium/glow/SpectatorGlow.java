package codes.castled.allium.glow;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** The saved spectator setting and the currently available permission defaults. */
final class SpectatorGlow {
    static final String PERMISSION = "allium.gamemode.spectator.glow";
    static final String TOGGLE = PERMISSION + ".toggle";
    static final String OFF = "off";
    static final String RESET = "reset";
    private static final String OVERRIDE = "override:";
    private static final NamespacedKey CHOICE = new NamespacedKey("allium", "spectator_glow_choice");
    private static final NamespacedKey GRANTS = new NamespacedKey("allium", "spectator_glow_grants");
    private static final List<String> COLORS = Stream.concat(GlowService.COLORS.keySet().stream(),
            Stream.of(GlowService.RAINBOW)).toList();

    static boolean canOpen(Player player) {
        if (player.hasPermission(PERMISSION)) return true;
        return !player.isPermissionSet(PERMISSION) && COLORS.stream().anyMatch(color -> granted(player, color));
    }

    static boolean choose(Player player, String choice, boolean override) {
        if (!OFF.equals(choice) && !RESET.equals(choice) && !COLORS.contains(choice)) return false;
        if (!override && (!canOpen(player) || !canSelect(player, choice))) return false;
        var data = player.getPersistentDataContainer();
        if (RESET.equals(choice)) data.remove(CHOICE);
        else data.set(CHOICE, PersistentDataType.STRING, override ? OVERRIDE + choice : choice);
        return true;
    }

    /** Null uses the regular glow. The saved off setting suppresses all glow in spectator. */
    static @Nullable String selection(Player player, boolean rememberGrants) {
        var data = player.getPersistentDataContainer();
        String saved = data.get(CHOICE, PersistentDataType.STRING);
        String override = null;
        if (saved != null && saved.startsWith(OVERRIDE)) {
            String color = saved.substring(OVERRIDE.length());
            if (OFF.equals(color) || COLORS.contains(color)) override = color;
        }
        if (override != null && !rememberGrants) return override;
        boolean base = player.hasPermission(PERMISSION);
        if (!base && player.isPermissionSet(PERMISSION)) return override;

        String previous = data.get(GRANTS, PersistentDataType.STRING);
        Set<String> granted = new LinkedHashSet<>();
        if (previous != null) {
            for (String color : previous.split(",")) {
                if (COLORS.contains(color) && granted(player, color)) granted.add(color);
            }
        }
        for (String color : COLORS) {
            if (!granted.contains(color) && granted(player, color)) granted.add(color);
        }
        if (rememberGrants) {
            String current = String.join(",", granted);
            if (current.isEmpty()) {
                if (previous != null) data.remove(GRANTS);
            } else if (!current.equals(previous)) {
                data.set(GRANTS, PersistentDataType.STRING, current);
            }
        }
        if (override != null) return override;
        if (!base && granted.isEmpty()) return null;
        if (OFF.equals(saved) && player.hasPermission(TOGGLE)) return OFF;
        if (granted.contains(saved)) return saved;
        return granted.isEmpty() ? "white" : granted.iterator().next();
    }

    private static boolean canSelect(Player player, String choice) {
        return switch (choice) {
            case RESET -> true;
            case OFF -> player.hasPermission(TOGGLE);
            default -> granted(player, choice);
        };
    }

    private static boolean granted(Player player, String color) {
        return player.hasPermission(PERMISSION + "." + color);
    }
}
