package codes.castled.allium.portable;

import java.lang.reflect.Method;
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
    private static volatile boolean missing;
    private static Method provider;
    private static Method userManager;
    private static Method getUser;
    private static Method cachedData;
    private static Method permissionData;
    private static Method checkPermission;

    private NativePermissions() {}

    /** Whether LuckPerms' API can be reached right now. */
    public static boolean available() {
        return api() != null;
    }

    /**
     * LuckPerms' verdict on {@code permission} for an online player: true or false when LuckPerms
     * sets it, null when it is undefined there or LuckPerms is not installed.
     */
    public static Boolean check(UUID player, String permission) {
        if (player == null || permission == null || permission.isEmpty()) return null;
        Object api = api();
        if (api == null) return null;
        try {
            Object users = userManager.invoke(api);
            Object user = getUser.invoke(users, player);
            if (user == null) return null;
            Object data = permissionData.invoke(cachedData.invoke(user));
            Object verdict = checkPermission.invoke(data, permission);
            String name = verdict == null ? "" : ((Enum<?>) verdict).name();
            if ("TRUE".equals(name)) return Boolean.TRUE;
            if ("FALSE".equals(name)) return Boolean.FALSE;
            return null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    /** {@link #check}, with {@code fallback} when LuckPerms has no say. */
    public static boolean has(UUID player, String permission, boolean fallback) {
        Boolean verdict = check(player, permission);
        return verdict == null ? fallback : verdict;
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
                    userManager = apiType.getMethod("getUserManager");
                    getUser = usersType.getMethod("getUser", UUID.class);
                    cachedData = userType.getMethod("getCachedData");
                    permissionData = cacheType.getMethod("getPermissionData");
                    checkPermission = dataType.getMethod("checkPermission", String.class);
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
