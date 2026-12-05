package codes.castled.allium.hide;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;

/** Some registered commands supply a native permission predicate without a permission string. */
public final class BukkitCommandPermissions {
    private static final ClassValue<Boolean> CUSTOM_TEST = new ClassValue<Boolean>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("testPermissionSilent", CommandSender.class).getDeclaringClass() != Command.class;
            } catch (NoSuchMethodException | SecurityException unavailable) {
                return false;
            }
        }
    };

    private BukkitCommandPermissions() {}

    public static boolean nativeTestDenies(Command command, CommandSender sender) {
        return CUSTOM_TEST.get(command.getClass()) && !command.testPermissionSilent(sender);
    }
}
