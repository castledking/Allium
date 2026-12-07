package codes.castled.allium.command.diagnostics;

import codes.castled.allium.PluginStart;
import codes.castled.allium.message.Messages;
import org.bukkit.command.CommandSender;

import java.util.Arrays;
import java.util.List;

/** One message of a diagnostic answer with its placeholders, so the answer can be built and tested apart from sending it. */
record Line(Messages message, String... replacements) {

    /** The value of {@code placeholder}, or null. */
    String value(String placeholder) {
        for (int i = 0; i + 1 < replacements.length; i += 2) if (replacements[i].equals(placeholder)) return replacements[i + 1];
        return null;
    }

    /** Sends each line, with its click and hover text for a player. */
    static void sendAll(PluginStart plugin, CommandSender sender, List<Line> lines) {
        for (Line line : lines) plugin.getMessageManager().sendInteractive(sender, line.message(), line.replacements());
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Line line && line.message == message && Arrays.equals(line.replacements, replacements);
    }

    @Override
    public int hashCode() {
        return 31 * message.hashCode() + Arrays.hashCode(replacements);
    }

    @Override
    public String toString() {
        return message.name() + Arrays.toString(replacements);
    }
}
