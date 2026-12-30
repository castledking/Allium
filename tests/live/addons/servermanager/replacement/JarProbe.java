package smoke;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.java.JavaPlugin;

/** Disposable plugin for checking the code, permissions and lazy classes of a replacement JAR. */
public final class JarProbe extends JavaPlugin {
    @Override public void onEnable() {
        mark("enable");
        var permission = getServer().getPluginManager().getPermission("jarprobe.canary");
        boolean registered = permission != null && permission.getDefault() == PermissionDefault.FALSE
                && Boolean.TRUE.equals(permission.getChildren().get("jarprobe.child"));
        getLogger().info("JARPROBE permission restored=" + registered);
    }

    @Override public void onDisable() {
        mark("disable");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equals("lazy")) {
            getLogger().info("JARPROBE lazy loaded=" + LazyMarker.version());
            return true;
        }
        if (args.length != 0) return false;
        mark("status");
        return true;
    }

    private static final class LazyMarker {
        static String version() { return "VERSION_HERE"; }
    }

    private void mark(String phase) {
        getLogger().info("JARPROBE " + phase + " code=VERSION_HERE descriptor=" + getDescription().getVersion()
                + " loader=" + System.identityHashCode(getClassLoader()) + " instance=" + System.identityHashCode(this)
                + " thread=" + Thread.currentThread().getName());
    }
}
