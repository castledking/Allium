package codes.castled.allium.hide;

import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.cacheddata.CachedPermissionData;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.platform.PlayerAdapter;
import net.luckperms.api.util.Tristate;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/** Bukkit's configured alt parent and its command permission denials. */
public final class BukkitAltCommandGroup {
    private static final Predicate<String> NO_DENIALS = permission -> false;

    private BukkitAltCommandGroup() {}

    public static String configuredName(ConfigurationSection alts) {
        String name = alts == null ? "alt" : alts.getString("group", "alt");
        if (name == null || !name.matches("[A-Za-z0-9_.-]{1,64}")) {
            throw new IllegalArgumentException("alts.group must be a plain group name");
        }
        return name.toLowerCase(Locale.ROOT);
    }

    public static String enabledName(ConfigurationSection config) {
        if (config != null && !config.getBoolean("modules.alts", true)) return null;
        try {
            return configuredName(config == null ? null : config.getConfigurationSection("alts"));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** An explicit empty list exposes the regular command roots named in the alt rule list. */
    public static Set<String> feedbackRoots(ConfigurationSection group) {
        if (!hasEmptyCompletions(group)) return Collections.emptySet();
        Set<String> roots = new LinkedHashSet<>();
        for (String command : group.getStringList("commands")) {
            String path = HidePolicyEngine.normalize(command);
            if (!path.isEmpty() && path.indexOf(' ') < 0 && path.indexOf('*') < 0) roots.add(path);
        }
        return Collections.unmodifiableSet(roots);
    }

    public static boolean hasEmptyCompletions(ConfigurationSection group) {
        return group != null && group.isList("tabcompletes") && group.getList("tabcompletes").isEmpty();
    }

    public static boolean isMember(Player player, String group, boolean fallback) {
        if (group == null || !usesLuckPerms(player)) return fallback;
        try {
            return LuckPerms.isMember(player, group);
        } catch (RuntimeException | LinkageError unavailable) {
            return fallback;
        }
    }

    public static Predicate<String> permissionDenials(Player player, String group) {
        if (group == null || !usesLuckPerms(player)) return NO_DENIALS;
        try {
            return LuckPerms.permissionDenials(player, group);
        } catch (RuntimeException | LinkageError unavailable) {
            return NO_DENIALS;
        }
    }

    /** Bukkit expressions can contain alternative permissions separated by semicolons. */
    public static boolean blocksPermission(Player player, String permission, Predicate<String> denies) {
        if (denies == NO_DENIALS || permission == null || permission.isEmpty()) return false;
        if (permission.indexOf(';') < 0) return denies.test(permission);

        boolean denied = false;
        for (String node : permission.split(";")) {
            if (denies.test(node)) denied = true;
            else if (player.hasPermission(node)) return false;
        }
        return denied;
    }

    private static boolean usesLuckPerms(Player player) {
        if (player.getServer() == null) return false;
        Plugin plugin = player.getServer().getPluginManager().getPlugin("LuckPerms");
        return plugin != null && plugin.isEnabled();
    }

    /** Keep optional provider types out of the classes linked by Bukkit without LuckPerms. */
    private static final class LuckPerms {
        static boolean isMember(Player player, String name) {
            PlayerAdapter<Player> adapter = LuckPermsProvider.get().getPlayerAdapter(Player.class);
            for (Group group : adapter.getUser(player).getInheritedGroups(adapter.getQueryOptions(player))) {
                if (group.getName().equals(name)) return true;
            }
            return false;
        }

        static Predicate<String> permissionDenials(Player player, String name) {
            net.luckperms.api.LuckPerms api = LuckPermsProvider.get();
            Group group = api.getGroupManager().getGroup(name);
            if (group == null) return NO_DENIALS;
            PlayerAdapter<Player> adapter = api.getPlayerAdapter(Player.class);
            CachedPermissionData permissions = group.getCachedData().getPermissionData(adapter.getQueryOptions(player));
            return node -> permissions.checkPermission(node) == Tristate.FALSE;
        }
    }
}
