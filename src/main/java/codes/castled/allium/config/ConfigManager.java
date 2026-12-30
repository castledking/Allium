package codes.castled.allium.config;

import codes.castled.allium.portable.ConfigLayout;
import codes.castled.allium.PluginStart;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.configuration.InvalidConfigurationException;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

public final class ConfigManager {

    private final PluginStart plugin;
    private final Map<String, FileConfiguration> configs = new HashMap<>();

    private BackupManager backupManager;
    private ConfigVersionManager versionManager;
    private ResourceSyncManager syncManager;
    private RestartSettings startup;
    /** Module files whose settings are still read from config.yml because they could not be moved. */
    private java.util.Set<String> unmovedModules = java.util.Set.of();

    public ConfigManager(PluginStart plugin) {
        this.plugin = plugin;
    }

    public void loadAll() {
        plugin.saveDefaultConfig();
        migrateInstalledLegacyConfig();
        moveModuleSettings();
        plugin.reloadConfig();
        configs.put("config", plugin.getConfig());

        backupManager = new BackupManager(plugin);
        syncManager = new ResourceSyncManager(plugin);
        versionManager = new ConfigVersionManager(plugin, backupManager);

        syncManager.syncResource("config.yml");
        for (String module : ConfigLayout.files()) {
            if (!unmovedModules.contains(module)) syncManager.syncResource(ConfigLayout.path(module), ConfigLayout.installed(module));
        }
        plugin.reloadConfig();
        mergeModuleSettings(plugin.getConfig());
        configs.put("config", plugin.getConfig());

        versionManager.migrate();
        if (startup == null) startup = RestartSettings.read(plugin.getConfig());

        backupManager.pruneOldBackups(10);
    }

    /** Moves chat, moderation and creative manager settings out of an older config.yml into modules/, once. */
    private void moveModuleSettings() {
        try {
            var moved = ModuleFiles.migrate(plugin.getDataFolder().toPath(), plugin::getResource,
                    line -> plugin.logger().info(line), line -> plugin.logger().warning(line));
            unmovedModules = moved.skipped();
        } catch (IOException error) {
            unmovedModules = new java.util.LinkedHashSet<>(ConfigLayout.files());
            plugin.logger().warning("Could not move settings into modules/ (" + error.getMessage() + "); they stay in config.yml.");
        }
    }

    /** Reads modules/*.yml into {@code config} (and the bundled ones into its defaults). */
    private void mergeModuleSettings(FileConfiguration config) {
        try {
            ModuleFiles.merge(config, plugin.getDataFolder().toPath(), plugin::getResource, unmovedModules);
        } catch (IOException | InvalidConfigurationException error) {
            plugin.logger().severe("Could not read " + error.getMessage() + "; Allium uses the defaults for those settings"
                    + " until the file is fixed and /allium reload is run.");
        }
    }

    /** Module files whose settings are still in config.yml (they could not be moved). */
    public java.util.Set<String> unmovedModules() {
        return unmovedModules;
    }

    /**
     * Carries a legacy config.yml into this Allium's layout on its first load, and moves legacy
     * sections out of a config.yml that an earlier version carried over whole. The legacy file is
     * kept untouched as config.legacy.yml (an earlier carry-over keeps config.yml.before-legacy-cleanup).
     */
    private void migrateInstalledLegacyConfig() {
        Path folder = plugin.getDataFolder().toPath();
        Path file = folder.resolve("config.yml");
        try {
            var current = LegacyConfigMigration.read(file);
            var defaults = ModuleFiles.bundledAll(plugin::getResource);
            boolean firstLoad = LegacyConfigMigration.legacy(current);
            var leftovers = firstLoad ? java.util.List.<String>of() : LegacyConfigMigration.leftovers(current, defaults);
            if (!firstLoad && leftovers.isEmpty()) return;
            YamlConfiguration source = firstLoad ? current : LegacyConfigMigration.extractLeftovers(current, defaults);
            var plan = LegacyConfigMigration.plan(source, defaults);
            java.util.List<LegacyConfigMigration.AppliedMove> allOutcomes = new java.util.ArrayList<>();
            YamlConfiguration target;
            LegacyConfigMigration.Result rootResult;
            if (firstLoad) {
                LegacyConfigMigration.backup(file, file.resolveSibling(LegacyConfigMigration.SOURCE));
                target = defaults;
                rootResult = LegacyConfigMigration.apply(plan.into("config.yml"), target, null);
                target.set("config-version", ConfigVersionManager.CURRENT_VERSION);
            } else {
                LegacyConfigMigration.backup(file, file.resolveSibling(LegacyConfigMigration.CLEANUP_BACKUP));
                if (!Files.exists(file.resolveSibling(LegacyConfigMigration.SOURCE))) {
                    Files.copy(file, file.resolveSibling(LegacyConfigMigration.SOURCE));
                }
                target = current;
                rootResult = LegacyConfigMigration.apply(plan.into("config.yml"), target, defaults);
                LegacyConfigMigration.removeLegacy(target, plan, defaults);
            }
            allOutcomes.addAll(rootResult.outcomes());
            int appliedCount = rootResult.changed().size();
            int equalCount = rootResult.equal().size();
            int conflictCount = rootResult.kept().size();
            for (String other : java.util.List.of("autorestart.yml", "explosions.yml")) {
                var moves = plan.into(other);
                if (moves.isEmpty()) continue;
                Path otherFile = ConfigLayout.featureFile(folder, other);
                if (!Files.exists(otherFile)) plugin.saveResource(ConfigLayout.path(other), false);
                var otherConfig = LegacyConfigMigration.read(otherFile);
                var result = LegacyConfigMigration.apply(moves, otherConfig, bundled(ConfigLayout.path(other)));
                allOutcomes.addAll(result.outcomes());
                appliedCount += result.changed().size();
                equalCount += result.equal().size();
                conflictCount += result.kept().size();
                if (!result.changed().isEmpty()) YamlFiles.replace(otherFile, otherConfig);
            }
            ModuleFiles.route(target, folder, plugin::getResource);
            YamlFiles.replace(file, target);
            Path report = folder.resolve(LegacyConfigMigration.REPORT);
            Files.createDirectories(report.getParent());
            Files.writeString(report, LegacyConfigMigration.report(plan, allOutcomes, (firstLoad
                    ? "Legacy Allium's config.yml, carried into this Allium's config.yml on "
                    : "Legacy sections moved out of config.yml on ") + java.time.LocalDate.now() + "."));
            plugin.logger().info((firstLoad ? "Carried the legacy config.yml into this Allium's layout: "
                    : "Moved legacy sections out of config.yml: ") + appliedCount + " applied, " + equalCount
                    + " already equal, " + conflictCount + " conflict-kept, " + plan.delegated().size()
                    + " delegated, " + plan.retired().size() + " retired. The legacy file is "
                    + LegacyConfigMigration.SOURCE + "; see " + LegacyConfigMigration.REPORT + ".");
        } catch (IOException | InvalidConfigurationException error) {
            throw new IllegalStateException("Could not read or carry over config.yml", error);
        }
    }

    /** {@code /allium import config [apply]}: carries legacy settings into the current config again, keeping local edits. */
    public void importLegacyConfig(boolean apply, Consumer<String> reply) throws IOException, InvalidConfigurationException {
        Path folder = plugin.getDataFolder().toPath();
        Path file = folder.resolve("config.yml");
        Path sourceFile = codes.castled.allium.importer.LegacyTidy.source(folder, LegacyConfigMigration.SOURCE);
        Path formatBackup = file.resolveSibling("config.yml.before-format");
        if (!Files.isRegularFile(sourceFile) && Files.isRegularFile(formatBackup)
                && LegacyConfigMigration.legacy(LegacyConfigMigration.read(formatBackup))) {
            sourceFile = formatBackup;
        }
        if (!Files.isRegularFile(sourceFile)) {
            reply.accept("&cPut the pre-recode settings in plugins/Allium/" + LegacyConfigMigration.SOURCE + " first.");
            return;
        }
        var defaults = ModuleFiles.bundledAll(plugin::getResource);
        var plan = LegacyConfigMigration.plan(LegacyConfigMigration.read(sourceFile), defaults);
        var target = LegacyConfigMigration.read(file);
        ModuleFiles.restore(target, moduleSettings(folder));
        var result = LegacyConfigMigration.apply(plan.into("config.yml"), target, defaults);
        Map<String, YamlConfiguration> others = new java.util.LinkedHashMap<>();
        Map<String, LegacyConfigMigration.Result> otherResults = new java.util.LinkedHashMap<>();
        for (String other : java.util.List.of("autorestart.yml", "explosions.yml")) {
            var moves = plan.into(other);
            if (moves.isEmpty()) continue;
            Path otherFile = ConfigLayout.featureFile(folder, other);
            var otherConfig = Files.exists(otherFile) ? LegacyConfigMigration.read(otherFile) : bundled(ConfigLayout.path(other));
            others.put(other, otherConfig);
            otherResults.put(other, LegacyConfigMigration.apply(moves, otherConfig, bundled(ConfigLayout.path(other))));
        }
        int changed = result.changed().size() + otherResults.values().stream().mapToInt(r -> r.changed().size()).sum();
        int equal = result.equal().size() + otherResults.values().stream().mapToInt(r -> r.equal().size()).sum();
        int kept = result.kept().size() + otherResults.values().stream().mapToInt(r -> r.kept().size()).sum();
        reply.accept("&7Legacy config: &f" + changed + " &7to apply, &f" + equal + " &7already equal, &f"
                + kept + " &7conflict-kept, &f" + plan.delegated().size() + " &7delegated, &f"
                + plan.retired().size() + " &7retired.");
        plugin.logger().info("Legacy config import: config.yml " + result.changed() + ", kept " + result.kept()
                + "; " + otherResults);
        if (!apply || changed == 0) return;
        LegacyConfigMigration.backup(file, file.resolveSibling("config.yml.before-legacy-import"));
        if (!result.changed().isEmpty()) {
            for (String module : ConfigLayout.files()) {
                Path moduleFile = folder.resolve(ConfigLayout.installed(module));
                if (Files.exists(moduleFile)) LegacyConfigMigration.backup(moduleFile, moduleFile.resolveSibling(moduleFile.getFileName() + ".before-legacy-import"));
            }
            ModuleFiles.route(target, folder, plugin::getResource);
            YamlFiles.normalize(file, target);
        }
        for (var entry : others.entrySet()) {
            if (otherResults.get(entry.getKey()).changed().isEmpty()) continue;
            Path otherFile = ConfigLayout.featureFile(folder, entry.getKey());
            if (Files.exists(otherFile)) {
                LegacyConfigMigration.backup(otherFile, otherFile.resolveSibling(entry.getKey() + ".before-legacy-import"));
            } else {
                plugin.saveResource(ConfigLayout.path(entry.getKey()), false);
            }
            YamlFiles.normalize(otherFile, entry.getValue());
        }
        reply.accept("&aSaved legacy settings. Restart Allium's server to activate the imported configuration.");
    }

    /** The settings in modules/*.yml as they are on disk, keyed by top-level key. */
    private Map<String, Object> moduleSettings(Path folder) throws IOException, InvalidConfigurationException {
        YamlConfiguration merged = new YamlConfiguration();
        ModuleFiles.merge(merged, folder, name -> null, unmovedModules);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (String key : merged.getKeys(false)) out.put(key, ModuleFiles.plain(merged, key));
        return out;
    }

    private YamlConfiguration bundled(String name) throws IOException, InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        try (var reader = new InputStreamReader(plugin.getResource(name), StandardCharsets.UTF_8)) {
            yaml.load(reader);
        }
        return yaml;
    }

    public FileConfiguration loadConfig(String name) {
        File file = new File(plugin.getDataFolder(), name + ".yml");
        if (!file.exists()) {
            if (plugin.getResource(name + ".yml") != null) {
                plugin.saveResource(name + ".yml", false);
            }
        }
        FileConfiguration config = YamlConfiguration.loadConfiguration(file);
        configs.put(name, config);
        return config;
    }

    public void saveConfig(String name) {
        FileConfiguration config = configs.get(name);
        if (config == null) return;
        File file = new File(plugin.getDataFolder(), name + ".yml");
        try {
            config.save(file);
        } catch (IOException e) {
            plugin.logger().severe("Failed to save " + name + ".yml: " + e.getMessage());
        }
    }

    public FileConfiguration getConfig(String name) {
        return configs.get(name);
    }

    public void reloadAll() {
        configs.clear();
        loadAll();
    }

    /**
     * Reads and parses {@code config.yml} into a candidate {@link YamlConfiguration} with bundled
     * defaults attached, without mutating {@code plugin.getConfig()} or writing to disk.
     */
    public YamlConfiguration prepareRootConfig() throws IOException, InvalidConfigurationException {
        Path file = plugin.getDataFolder().toPath().resolve("config.yml");
        YamlConfiguration candidate = new YamlConfiguration();
        if (Files.isRegularFile(file)) {
            candidate.load(file.toFile());
        }
        if (plugin.getResource("config.yml") != null) {
            candidate.setDefaults(bundled("config.yml"));
        }
        ModuleFiles.merge(candidate, plugin.getDataFolder().toPath(), plugin::getResource, unmovedModules);
        return candidate;
    }

    /** The config object itself is mutable and is replaced on every reload. Neither event restarts the server. */
    record RestartSettings(Object database, Object modules, Object addons) {
        static RestartSettings read(FileConfiguration config) {
            // getValues(true) also returns nested ConfigurationSection instances, compared by identity.
            return new RestartSettings(ModuleFiles.plain(config, "database"), ModuleFiles.plain(config, "modules"),
                    ModuleFiles.plain(config, "addons.enabled"));
        }

        java.util.List<ReloadReport.Entry> pending(FileConfiguration config) {
            var next = read(config);
            java.util.List<ReloadReport.Entry> notices = new java.util.ArrayList<>();
            if (!java.util.Objects.equals(database, next.database)) {
                notices.add(new ReloadReport.Entry("database", "database backend changes take effect after a server restart"));
            }
            if (!java.util.Objects.equals(modules, next.modules)) {
                notices.add(new ReloadReport.Entry("modules", "module enable/disable changes take effect after a server restart"));
            }
            if (!java.util.Objects.equals(addons, next.addons)) {
                notices.add(new ReloadReport.Entry("addons", "addon enable/disable changes take effect after a server restart"));
            }
            return notices;
        }
    }

    public java.util.List<ReloadReport.Entry> pendingRestart() {
        return startup.pending(plugin.getConfig());
    }

    /** Reports restart-only root settings whose values differ between {@code previous} and {@code next}. */
    public static java.util.List<ReloadReport.Entry> detectRestartOnlyChanges(
            FileConfiguration previous,
            FileConfiguration next
    ) {
        if (previous == null || next == null) return java.util.List.of();
        return RestartSettings.read(previous).pending(next);
    }

    public BackupManager getBackupManager() {
        return backupManager;
    }

    public ConfigVersionManager getVersionManager() {
        return versionManager;
    }

    public ResourceSyncManager getSyncManager() {
        return syncManager;
    }
}
