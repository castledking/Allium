package codes.castled.allium.config;

import codes.castled.allium.PluginStart;
import codes.castled.allium.message.LanguagePaletteFile;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;

public final class ResourceSyncManager {

    private final PluginStart plugin;

    public ResourceSyncManager(PluginStart plugin) {
        this.plugin = plugin;
    }

    public int syncResource(String resourcePath) {
        return syncResource(resourcePath, resourcePath);
    }

    /** Syncs bundled {@code resourcePath} into {@code installedPath} (relative to the data folder), which may differ. */
    public int syncResource(String resourcePath, String installedPath) {
        InputStream bundled = plugin.getResource(resourcePath);
        if (bundled == null) return 0;

        File installedFile = new File(plugin.getDataFolder(), installedPath);
        if (!installedFile.exists()) {
            if (installedPath.equals(resourcePath)) {
                plugin.saveResource(resourcePath, false);
            } else {
                try (InputStream in = bundled) {
                    java.nio.file.Files.createDirectories(installedFile.toPath().getParent());
                    java.nio.file.Files.copy(in, installedFile.toPath());
                } catch (IOException e) {
                    plugin.logger().warning("Could not create " + installedPath + ": " + e.getMessage());
                }
            }
            return -1;
        }

        FileConfiguration defaults;
        try (InputStreamReader reader = new InputStreamReader(bundled, StandardCharsets.UTF_8)) {
            defaults = YamlConfiguration.loadConfiguration(reader);
        } catch (IOException e) {
            plugin.logger().severe("Failed to read bundled resource: " + resourcePath);
            return 0;
        }

        YamlConfiguration installed = new YamlConfiguration();
        try { installed.load(installedFile); }
        catch (IOException | org.bukkit.configuration.InvalidConfigurationException invalid) {
            plugin.logger().warning("Kept invalid YAML untouched: " + installedPath);return 0;
        }
        if (resourcePath.startsWith("lang/") && defaults.isConfigurationSection("colors") && !installed.contains("colors")) {
            try {
                if (LanguagePaletteFile.addDefaults(installedFile.toPath())) installed.load(installedFile);
            } catch (IOException | org.bukkit.configuration.InvalidConfigurationException error) {
                plugin.logger().warning("Could not add colors to " + resourcePath);
                return 0;
            }
        }
        int recolored=resourcePath.startsWith("lang/")?LanguageColors.upgrade(installed,resourcePath):0;
        if(recolored>0){
            var backup=installedFile.toPath().resolveSibling(installedFile.getName()+".before-color-fix");
            try{if(!java.nio.file.Files.exists(backup))java.nio.file.Files.copy(installedFile.toPath(),backup,java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);}
            catch(IOException error){plugin.logger().warning("Kept language unchanged: color-upgrade backup failed for "+resourcePath);return 0;}
        }
        int added = mergeDefaults(defaults, installed, "");

        try {
            YamlFiles.normalize(installedFile.toPath(),installed);
            if(added>0)plugin.logger().info("Synced " + added + " missing key(s) into " + installedPath);
        }catch(IOException error){plugin.logger().warning("YAML normalization failed: "+installedPath);}

        return added;
    }

    /**
     * Adds keys the installed file is missing. A message entry ({@code text}/{@code sound}/
     * {@code volume}/{@code pitch}) is one value: once the file has it in any form, its parts are
     * the operator's, so a deliberately omitted volume or pitch is never put back.
     */
    int mergeDefaults(ConfigurationSection defaults, ConfigurationSection target, String path) {
        int added = 0;
        Set<String> keys = defaults.getKeys(false);

        for (String key : keys) {
            String fullPath = path.isEmpty() ? key : path + "." + key;

            if (defaults.isConfigurationSection(key)) {
                ConfigurationSection defaultSection = defaults.getConfigurationSection(key);
                if (defaultSection == null) continue;
                if (isMessageEntry(defaultSection)) {
                    if (!target.contains(key)) {
                        target.set(key, defaults.get(key));
                        added++;
                    }
                    continue;
                }

                if (!target.isConfigurationSection(key)) {
                    if (!target.contains(key)) {
                        target.createSection(key);
                        added++;
                    } else {
                        continue;
                    }
                }

                ConfigurationSection targetSection = target.getConfigurationSection(key);
                if (targetSection != null) {
                    added += mergeDefaults(defaultSection, targetSection, fullPath);
                }
            } else {
                if (!target.contains(key)) {
                    target.set(key, defaults.get(key));
                    added++;
                    plugin.logger().debug("Inserted missing key: " + fullPath);
                }
            }
        }

        return added;
    }

    static boolean isMessageEntry(ConfigurationSection section) {
        Set<String> keys = section.getKeys(false);
        return (keys.contains("text") || keys.contains("sound"))
                && Set.of("text", "sound", "volume", "pitch").containsAll(keys);
    }
}
