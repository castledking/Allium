package codes.castled.allium.brigadier;

import com.mojang.brigadier.CommandDispatcher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** A dispatcher Minecraft replaces (on /reload) is not kept alive by Allium's record of it. */
class NativeCommandTreeReleaseTest {
    @TempDir
    Path folder;

    @Test
    void aDroppedDispatcherCanBeCollected() throws Exception {
        WeakReference<CommandDispatcher<TestPlatform.Source>> released = register();
        List<byte[]> pressure = new ArrayList<>();
        for (int attempt = 0; attempt < 20 && released.get() != null; attempt++) {
            System.gc();
            pressure.add(new byte[1 << 20]);
            Thread.sleep(20);
        }
        assertNull(released.get(), "the tree should hold its dispatcher weakly");
    }

    private WeakReference<CommandDispatcher<TestPlatform.Source>> register() {
        TestPlatform platform = new TestPlatform(folder);
        CommandDispatcher<TestPlatform.Source> dispatcher = new CommandDispatcher<>();
        NativeCommands.register(dispatcher, platform);
        assertNotNull(NativeCommandTree.of(dispatcher));
        assertSame(dispatcher, NativeCommandTree.of(dispatcher).dispatcher());
        return new WeakReference<>(dispatcher);
    }
}
