package codes.castled.allium.importer;

import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.Nullable;

/** Command service supplied by the optional Importer addon. */
public interface ImportCommands {
    void run(CommandSender sender, String source, @Nullable String reviewedRun);
    boolean running();
}
