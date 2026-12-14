package codes.castled.allium.sign;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/** Only explicit saves publish drafts. A stale editor cannot replace a newer definition. */
final class InteractiveCommandStore {
    private final Path file;
    private volatile Map<String, InteractiveCommand> commands = Map.of();

    InteractiveCommandStore(Path file) {
        this.file = file;
    }

    Map<String, InteractiveCommand> commands() { return commands; }

    synchronized void reload() throws IOException {
        Map<String, InteractiveCommand> next = new TreeMap<>();
        if (Files.exists(file)) {
            var yaml = new YamlConfiguration();
            try {
                yaml.load(file.toFile());
                for (String name : yaml.getKeys(false)) {
                    var section = yaml.getConfigurationSection(name);
                    if (section == null) throw new IllegalArgumentException("Expected a section for " + name);
                    if (!section.isList("actions") || section.getStringList("actions").isEmpty()
                            || section.getStringList("actions").size() != section.getList("actions").size()
                            || !section.isBoolean("public") || !section.isInt("cooldown") || !section.isString("permission")) {
                        throw new IllegalArgumentException("Invalid actions or settings for " + name);
                    }
                    var command = new InteractiveCommand(name, UUID.fromString(section.getString("id", "")),
                            section.getBoolean("public"), section.getString("permission", ""), section.getInt("cooldown"),
                            section.getStringList("lines"), section.getStringList("actions").stream()
                            .map(InteractiveCommand.Action::parse).toList());
                    if (next.put(command.name(), command) != null) throw new IllegalArgumentException("Duplicate " + name);
                }
            } catch (InvalidConfigurationException | IllegalArgumentException invalid) {
                throw new IOException("Check " + file.getFileName() + " (" + invalid.getMessage() + ")", invalid);
            }
        }
        commands = Map.copyOf(next);
    }

    synchronized void save(InteractiveCommand previous, InteractiveCommand updated) throws IOException {
        String name = updated == null ? previous.name() : updated.name();
        if (commands.get(name) != previous) throw new IllegalArgumentException("This entry changed. Reopen /icmd edit " + name + ".");
        var next = new TreeMap<>(commands);
        if (updated == null) next.remove(name);
        else next.put(name, updated);
        var yaml = new YamlConfiguration();
        for (var command : next.values()) {
            var entry = yaml.createSection(command.name());
            entry.set("id", command.id().toString());
            entry.set("public", command.published());
            entry.set("permission", command.permission());
            entry.set("cooldown", command.cooldown());
            entry.set("lines", command.lines());
            entry.set("actions", command.actions().stream().map(InteractiveCommand.Action::line).toList());
        }
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "ic-", ".tmp");
        try {
            Files.writeString(temp, yaml.saveToString());
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unavailable) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        commands = Map.copyOf(next);
    }
}
