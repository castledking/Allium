package codes.castled.allium.message;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Adds a palette to an existing bundled locale without rewriting any of its message or sound entries. */
public final class LanguagePaletteFile {
    private LanguagePaletteFile() {
    }

    /** Call after reading the file and finding that its top-level {@code colors} key is absent. */
    public static boolean addDefaults(Path file) throws IOException {
        String original = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        String newline = original.contains("\r\n") ? "\r\n" : "\n";
        int start = original.startsWith("\ufeff") ? 1 : 0;
        while (start < original.length()) {
            int end = original.indexOf('\n', start);
            String line = original.substring(start, end < 0 ? original.length() : end).trim();
            if (!line.isEmpty() && !line.startsWith("#") && !line.startsWith("%")
                    && !line.equals("---") && !line.startsWith("--- #")) {
                // Flow mappings, lists and scalar documents cannot accept a new block key here.
                if (!line.matches("(?:[A-Za-z0-9_-]+|'[^']+'|\"[^\"]+\"):.*")) return false;
                break;
            }
            start = end < 0 ? original.length() : end + 1;
        }

        StringBuilder header = new StringBuilder();
        if (start > 1 && original.charAt(start - 1) != '\n') header.append(newline);
        header.append("# Edit the codes used by this locale's named color placeholders.").append(newline);
        header.append("# Use codes such as '&7', '&#FCD05C', or '<#FCD05C>'.").append(newline);
        header.append("# Use {color:name} when a message already uses {name} for a value.").append(newline);
        header.append("colors:").append(newline);
        LanguagePalette.DEFAULT.colors().forEach((name, code) -> header.append("  ").append(name)
                .append(": '").append(code).append('\'').append(newline));

        Path temporary = Files.createTempFile(file.toAbsolutePath().getParent(), ".allium-lang-", ".tmp");
        try {
            Files.write(temporary, (original.substring(0, start) + header + newline + original.substring(start))
                    .getBytes(StandardCharsets.UTF_8));
            try {
                Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(file));
            } catch (UnsupportedOperationException ignored) {
                // The filesystem does not expose POSIX permissions.
            }
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temporary);
        }
        return true;
    }
}
