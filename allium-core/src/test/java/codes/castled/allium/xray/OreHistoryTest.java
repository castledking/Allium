package codes.castled.allium.xray;

import codes.castled.allium.storage.ConnectionSource;
import codes.castled.allium.storage.SqlDialect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class OreHistoryTest {
    private static final UUID ALEX = UUID.randomUUID();
    private static final UUID STEVE = UUID.randomUUID();
    private static final OreHistory.Site SITE = new OreHistory.Site("world", 4, -48, 8);

    @Test
    void totalsDiscoveriesAndWindowsPersistSeparately(@TempDir Path directory) throws Exception {
        ConnectionSource source = () -> DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("allium.db"));
        var history = new OreHistory(source, SqlDialect.SQLITE, "server-one");
        history.migrate();
        history.migrate();
        long time = 10_000_000;
        assertEquals(new OreHistory.Window(4, time), history.record(mining(ALEX, "Alex", "diamond", 1, 4, time), 60));
        history.record(mining(ALEX, "Alex", "diamond", 1, 0, time + 1_000), 60);
        history.record(mining(STEVE, "Steve", "emerald", 3, 3, time + 2_000), 60);
        assertEquals(new OreHistory.Window(7, time), history.record(mining(ALEX, "Alex", "diamond", 1, 3, time + 59_000), 60));
        assertEquals(new OreHistory.Window(5, time + 59_000),
                history.record(mining(ALEX, "Alex", "diamond", 1, 2, time + 61_000), 60));

        var reopened = new OreHistory(source, SqlDialect.SQLITE, "server-one");
        assertEquals(List.of(new OreHistory.Count("diamond", 4, 9)), reopened.stats(ALEX));
        assertEquals(List.of(2, 3, 4), reopened.log(ALEX, "diamond", 1).rows().stream().map(OreHistory.Discovery::found).toList());
        assertEquals(SITE, reopened.log(null, "emerald", 1).rows().get(0).site());
        assertEquals(List.of(new OreHistory.Ranking(ALEX, "Alex", 4), new OreHistory.Ranking(STEVE, "Steve", 3)),
                reopened.top(OreHistory.Metric.MINED, null, 1).rows());
        assertEquals(List.of(new OreHistory.Ranking(ALEX, "Alex", 9)), reopened.top(OreHistory.Metric.FOUND, "diamond", 1).rows());
        assertTrue(new OreHistory(source, SqlDialect.SQLITE, "server-two").log(null, null, 1).rows().isEmpty());
    }

    @Test
    void logPagesAreStableForDiscoveriesWithTheSameTime(@TempDir Path directory) throws Exception {
        var history = new OreHistory(() -> DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("allium.db")),
                SqlDialect.SQLITE, "server-one");
        history.migrate();
        for (int count = 1; count <= OreHistory.PAGE_SIZE + 1; count++) {
            history.record(mining(ALEX, "Alex", "diamond", 1, count, 1_000), 0);
        }
        var first = history.log(null, null, 1);
        var second = history.log(null, null, 2);
        assertTrue(first.more());
        assertEquals(OreHistory.PAGE_SIZE, first.rows().size());
        assertEquals(OreHistory.PAGE_SIZE + 1, first.rows().get(0).found());
        assertFalse(second.more());
        assertEquals(List.of(1), second.rows().stream().map(OreHistory.Discovery::found).toList());
    }

    private static OreHistory.Mining mining(UUID player, String name, String ore, int mined, int found, long time) {
        return new OreHistory.Mining(player, name, ore, mined, found, SITE, time, false);
    }
}
