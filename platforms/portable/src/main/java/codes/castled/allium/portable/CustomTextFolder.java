package codes.castled.allium.portable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Where the operator-written text pages live on every platform: {@code plugins/Allium/customtext/}
 * holds {@code info.txt}, {@code rules.txt}, {@code motd.txt}, {@code custom.txt},
 * {@code broadcasts.txt} and their per-player and per-group variants ({@code info_steve.txt}).
 *
 * <p>Allium 1.0 kept them in {@code plugins/Allium/} itself. {@link #migrate} moves them on the
 * first start, so a server keeps its pages.
 */
public final class CustomTextFolder {

    public static final String NAME = "customtext";

    /** The bundled pages, written into the folder when missing. */
    public static final String[] DEFAULTS = {"info.txt", "rules.txt", "motd.txt", "custom.txt", "broadcasts.txt"};

    /** A text page or one of its variants; {@code customtext.txt} is the pre-1.0 name of {@code custom.txt}. */
    private static final Pattern PAGE = Pattern.compile("(info|rules|motd|custom|customtext|broadcasts)(_[a-z0-9_.-]{1,64})?\\.txt");

    private CustomTextFolder() {}

    public static Path dir(Path dataFolder) {
        return dataFolder.resolve(NAME);
    }

    public static Path file(Path dataFolder, String fileName) {
        return dir(dataFolder).resolve(fileName);
    }

    /** Whether {@code fileName} is a text page or a variant of one. */
    public static boolean isPage(String fileName) {
        return fileName != null && PAGE.matcher(fileName.toLowerCase(Locale.ROOT)).matches();
    }

    /**
     * Moves every text page from {@code dataFolder} into {@code customtext/}. A page that already
     * exists there is left alone, and the old copy stays where it is with a warning.
     *
     * @return the names of the files moved
     */
    public static List<String> migrate(Path dataFolder, Consumer<String> info, Consumer<String> warning) {
        List<String> moved = new ArrayList<String>();
        if (dataFolder == null || !Files.isDirectory(dataFolder)) return moved;
        List<Path> pages = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dataFolder)) {
            for (Path entry : stream) {
                if (Files.isRegularFile(entry) && isPage(entry.getFileName().toString())) pages.add(entry);
            }
        } catch (IOException e) {
            warning.accept("Could not look for text pages to move into " + NAME + "/: " + e.getMessage());
            return moved;
        }
        if (pages.isEmpty()) return moved;
        Path dir = dir(dataFolder);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            warning.accept("Could not create " + NAME + "/ (" + e.getMessage() + "); the text pages stay where they are.");
            return moved;
        }
        for (Path page : pages) {
            String name = page.getFileName().toString();
            Path target = dir.resolve(name);
            if (Files.exists(target)) {
                warning.accept(name + " is in both plugins/Allium/ and " + NAME + "/. Allium reads " + NAME + "/" + name
                        + "; merge the old copy by hand and delete it.");
                continue;
            }
            try {
                Files.move(page, target);
                moved.add(name);
            } catch (IOException e) {
                warning.accept("Could not move " + name + " into " + NAME + "/ (" + e.getMessage() + "); move it by hand.");
            }
        }
        if (!moved.isEmpty()) info.accept("Moved " + String.join(", ", moved) + " into plugins/Allium/" + NAME + "/.");
        return moved;
    }

    /** Opens a bundled resource by name; null when there is none. */
    public interface Resources {
        InputStream open(String name) throws IOException;
    }

    /**
     * Writes {@code fileName} from {@code resources} into the folder when it is not there yet.
     *
     * @return false when the bundled page is missing or could not be written
     */
    public static boolean installDefault(Path dataFolder, String fileName, Resources resources) {
        Path target = file(dataFolder, fileName);
        if (Files.exists(target)) return true;
        try (InputStream in = resources.open(fileName)) {
            if (in == null) return false;
            Files.createDirectories(target.getParent());
            Files.copy(in, target);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
