package codes.castled.allium.neoforge.bootstrap;

import java.nio.file.Path;

public interface NeoForgeAdapter {
    void initialize(String version, Path origin);
}
