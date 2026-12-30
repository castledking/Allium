package smoke;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

public final class ReloadProbe extends JavaPlugin {
    private int count;

    @Override public void onEnable() {
        saveDefaultConfig();
        mark("enable", null);
    }

    @Override public void onDisable() {
        mark("disable", null);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) return false;
        switch (args[0]) {
            case "reload" -> {
                reloadConfig();
                count++;
                mark("reload", sender);
                sender.sendMessage("ReloadProbe applied " + getConfig().getString("token") + " via " + label);
            }
            case "refuse" -> {
                mark("refuse", sender);
                return false;
            }
            case "status" -> mark("status", sender);
            case "throw" -> throw new IllegalStateException("intentional ReloadProbe test exception");
            default -> { return false; }
        }
        return true;
    }

    private void mark(String stage, CommandSender sender) {
        String global = "na";
        try { global = Bukkit.class.getMethod("isGlobalTickThread").invoke(null).toString(); }
        catch (ReflectiveOperationException ignored) {}
        getLogger().info("PROBE " + stage + " token=" + getConfig().getString("token") + " count=" + count
            + " sender=" + (sender == null ? "-" : sender.getName())
            + " console=" + (sender != null && sender == Bukkit.getConsoleSender())
            + " global=" + global + " primary=" + Bukkit.isPrimaryThread()
            + " loader=" + System.identityHashCode(getClassLoader()) + " instance=" + System.identityHashCode(this)
            + " thread=" + Thread.currentThread().getName());
    }
}
