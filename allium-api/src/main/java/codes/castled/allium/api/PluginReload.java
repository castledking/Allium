package codes.castled.allium.api;

/**
 * Optional in-place reload for a Bukkit plugin. Register one provider with the Bukkit services
 * manager under the plugin that owns the settings. Consumers must select by plugin instance,
 * never by service priority. No class loader or plugin instance is replaced.
 *
 * <p>Called on the global tick thread (main thread on Spigot). Validate before publishing,
 * schedule any entity or region work on its owner, and log actionable diagnostics locally.
 * A rejected reload must not silently fall back to a console command.
 *
 * @since 1.13
 */
@FunctionalInterface
public interface PluginReload {
    enum Outcome {
        APPLIED,
        /** Live settings applied, some changes still require a restart. */
        RESTART_REQUIRED,
        REJECTED
    }

    Outcome reload() throws Exception;
}
