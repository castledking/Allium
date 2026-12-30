package codes.castled.allium.portable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Permission nodes on Fabric and NeoForge, read from LuckPerms when it is installed. Native servers
 * have no permission system of their own, so without LuckPerms (or for a node LuckPerms leaves
 * undefined) the caller's fallback decides, which is normally the vanilla operator level.
 *
 * <p>LuckPerms is reached through its public API by reflection, so Allium neither needs nor
 * bundles it.
 */
public final class NativePermissions {
    private static final Object LOCK = new Object();
    private static final String[] BUILT_IN_PERMISSIONS = {
            "allium.afk", "allium.afk.auto", "allium.afk.kick.exempt", "allium.afk.message",
            "allium.anvil.others", "allium.back.others", "allium.broadcasts.receive",
            "allium.chatshow", "allium.chat.item", "allium.chat.item.bypass", "allium.chat.inventory",
            "allium.chat.enderchest", "allium.chat.armor", "allium.chat.offhand", "allium.chat.token.ping",
            "allium.chat.token.pos", "allium.chat.token.money", "allium.chat.token.playtime",
            "allium.chat.token.gametime", "allium.chat.token.time", "allium.chat.token.*",
            "allium.give", "allium.give.bypass.policy", "allium.give.item.*",
            "allium.help", "allium.help.info", "allium.help.plugins",
            "allium.hide.admin", "allium.hide.bypass", "allium.kits.*", "allium.mods", "allium.nick.others",
            "allium.paytoggle", "allium.msgtoggle", "allium.tptoggle", "allium.pvp",
            "allium.skull", "allium.skull.modify", "allium.skull.others", "allium.skull.spawn",
            SilentActions.PERMISSION, SilentActions.BYPASS, "allium.sudo.exempt",
            "allium.toggle.broadcast", "allium.toggle.msg", "allium.toggle.pay", "allium.toggle.pvp",
            "allium.toggle.tpa", "allium.toggles",
            "allium.update.changelog", "allium.update.download", "allium.update.notify", "allium.vanish.see"
    };
    private static volatile boolean missing;
    private static Object discoveredWith;
    private static Method provider;
    private static Method userManager;
    private static Method getUser;
    private static Method cachedData;
    private static Method permissionData;
    private static Method checkPermission;
    private static Method queryPermission;
    private static Method resultValue;
    private static Method resultNode;
    private static Method nodeKey;
    private static Method metaData;
    private static Method getPrefix;
    private static Method getSuffix;

    public static final class ChatMeta {
        public static final ChatMeta EMPTY = new ChatMeta(null, null);

        public final String prefix;
        public final String suffix;

        public ChatMeta(String prefix, String suffix) {
            this.prefix = prefix == null ? "" : prefix;
            this.suffix = suffix == null ? "" : suffix;
        }
    }

    private NativePermissions() {}

    /** Whether LuckPerms' API can be reached right now. */
    public static boolean available() {
        return api() != null;
    }

    public static List<String> builtInNodes() {
        return Collections.unmodifiableList(Arrays.asList(BUILT_IN_PERMISSIONS));
    }

    /**
     * LuckPerms' native completion catalog learns names from permission checks. Warm the checks for
     * built-in nodes when the first cached user joins so administrators can discover them right away.
     */
    public static void discoverBuiltInPermissions(UUID player) {
        Object api = api();
        if (api == null) return;
        synchronized (LOCK) {
            if (discoveredWith == api) return;
            try {
                Object cached = cachedData(api, player);
                if (cached == null) return;
                Object data = permissionData.invoke(cached);
                for (String permission : BUILT_IN_PERMISSIONS) checkPermission.invoke(data, permission);
                discoveredWith = api;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                // Optional integration. If the cache is still loading, try another login.
            }
        }
    }

    /**
     * LuckPerms' verdict on {@code permission} for an online player: true or false when LuckPerms
     * sets it, null when it is undefined there or LuckPerms is not installed.
     */
    public static Boolean check(UUID player, String permission) {
        if (player == null || permission == null || permission.isEmpty()) return null;
        try {
            Object cached = cachedData(player);
            if (cached == null) return null;
            Object data = permissionData.invoke(cached);
            Object verdict = checkPermission.invoke(data, permission);
            String name = verdict == null ? "" : ((Enum<?>) verdict).name();
            if ("TRUE".equals(name)) return Boolean.TRUE;
            if ("FALSE".equals(name)) return Boolean.FALSE;
            return null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    /** The LuckPerms groups an online player is in, inherited ones included, sorted; empty without LuckPerms. */
    public static List<String> groups(UUID player) {
        Object api = api();
        if (api == null || player == null) return Collections.emptyList();
        try {
            Object user = getUser.invoke(userManager.invoke(api), player);
            if (user == null) return Collections.emptyList();
            ClassLoader loader = NativePermissions.class.getClassLoader();
            Class<?> holder = Class.forName("net.luckperms.api.model.PermissionHolder", false, loader);
            Class<?> options = Class.forName("net.luckperms.api.query.QueryOptions", false, loader);
            Method name = Class.forName("net.luckperms.api.model.group.Group", false, loader).getMethod("getName");
            Object query = holder.getMethod("getQueryOptions").invoke(user);
            Collection<?> found = (Collection<?>) holder.getMethod("getInheritedGroups", options).invoke(user, query);
            TreeSet<String> names = new TreeSet<String>();
            for (Object group : found) names.add(String.valueOf(name.invoke(group)));
            return new ArrayList<String>(names);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return Collections.emptyList();
        }
    }

    /** Online LuckPerms metadata, using the player's current query options. */
    public static ChatMeta chatMeta(UUID player) {
        if (player == null) return ChatMeta.EMPTY;
        try {
            Object cached = cachedData(player);
            if (cached == null) return ChatMeta.EMPTY;
            Object metadata = metaData.invoke(cached);
            return new ChatMeta((String) getPrefix.invoke(metadata), (String) getSuffix.invoke(metadata));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return ChatMeta.EMPTY;
        }
    }

    private static Object cachedData(UUID player) throws ReflectiveOperationException {
        Object api = api();
        return api == null ? null : cachedData(api, player);
    }

    private static Object cachedData(Object api, UUID player) throws ReflectiveOperationException {
        Object user = getUser.invoke(userManager.invoke(api), player);
        return user == null ? null : cachedData.invoke(user);
    }

    /** {@link #check}, with {@code fallback} when LuckPerms has no say. */
    public static boolean has(UUID player, String permission, boolean fallback) {
        Boolean verdict = check(player, permission);
        return verdict == null ? fallback : verdict;
    }

    /**
     * For permissions that restrict an already granted command. Fabric LuckPerms can treat a plain
     * parent as an implicit wildcard, e.g. allium.give would grant allium.give.bypass.policy.
     * Keep explicit wildcards and group grants, and respect a negative result from any source.
     */
    public static boolean hasExplicit(UUID player, String permission, boolean fallback) {
        try {
            Object cached = cachedData(player);
            if (cached == null || queryPermission == null) return fallback;
            Object result = queryPermission.invoke(permissionData.invoke(cached), permission);
            String value = ((Enum<?>) resultValue.invoke(result)).name();
            if ("FALSE".equals(value)) return false;
            if (!"TRUE".equals(value)) return fallback;
            Object node = resultNode.invoke(result);
            if (node == null) return fallback;
            String grant = (String) nodeKey.invoke(node);
            return permission.startsWith(grant + ".") ? fallback : true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return fallback;
        }
    }

    private static Object api() {
        if (missing) return null;
        try {
            synchronized (LOCK) {
                if (provider == null) {
                    ClassLoader loader = NativePermissions.class.getClassLoader();
                    Class<?> providerType = Class.forName("net.luckperms.api.LuckPermsProvider", false, loader);
                    Class<?> apiType = Class.forName("net.luckperms.api.LuckPerms", false, loader);
                    Class<?> usersType = Class.forName("net.luckperms.api.model.user.UserManager", false, loader);
                    Class<?> userType = Class.forName("net.luckperms.api.model.user.User", false, loader);
                    Class<?> cacheType = Class.forName("net.luckperms.api.cacheddata.CachedDataManager", false, loader);
                    Class<?> dataType = Class.forName("net.luckperms.api.cacheddata.CachedPermissionData", false, loader);
                    Class<?> metaType = Class.forName("net.luckperms.api.cacheddata.CachedMetaData", false, loader);
                    userManager = apiType.getMethod("getUserManager");
                    getUser = usersType.getMethod("getUser", UUID.class);
                    cachedData = userType.getMethod("getCachedData");
                    permissionData = cacheType.getMethod("getPermissionData");
                    checkPermission = dataType.getMethod("checkPermission", String.class);
                    try {
                        Class<?> result = Class.forName("net.luckperms.api.cacheddata.Result", false, loader);
                        resultValue = result.getMethod("result");
                        resultNode = result.getMethod("node");
                        nodeKey = Class.forName("net.luckperms.api.node.Node", false, loader).getMethod("getKey");
                        queryPermission = dataType.getMethod("queryPermission", String.class);
                    } catch (ClassNotFoundException | NoSuchMethodException olderApi) {
                        // Without the deciding node, child grants must use their configured defaults.
                        queryPermission = null;
                    }
                    metaData = cacheType.getMethod("getMetaData");
                    getPrefix = metaType.getMethod("getPrefix");
                    getSuffix = metaType.getMethod("getSuffix");
                    provider = providerType.getMethod("get");
                }
            }
            // Throws IllegalStateException until LuckPerms has finished loading; try again next time.
            return provider.invoke(null);
        } catch (ClassNotFoundException | NoSuchMethodException | LinkageError notInstalled) {
            missing = true;
            return null;
        } catch (ReflectiveOperationException | RuntimeException notReady) {
            return null;
        }
    }
}
