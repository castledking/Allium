package codes.castled.allium.xray;

import codes.castled.allium.storage.ConnectionSource;
import codes.castled.allium.storage.Migration;
import codes.castled.allium.storage.SchemaMigrator;
import codes.castled.allium.storage.SqlDialect;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Server-local mining totals and vein discoveries in Allium's database. Calls perform blocking JDBC. */
public final class OreHistory {
    public static final int PAGE_SIZE = 8;
    private static final String TOTALS = "allium_xray_totals";
    private static final String DISCOVERIES = "allium_xray_discoveries";

    public record Site(String world, int x, int y, int z) {
        public String coordinates() {
            return x + ", " + y + ", " + z;
        }
    }

    public record Mining(UUID player, String name, String ore, int mined, int found, Site site, long time, boolean tnt) {}
    public record Discovery(String name, String ore, int found, Site site, long time, boolean tnt) {}
    public record Count(String ore, long mined, long found) {}
    public record Ranking(UUID player, String name, long count) {}
    public record Page<T>(List<T> rows, boolean more) {}
    public record Window(long found, long firstAt) {}

    public enum Metric {
        MINED("mined"), FOUND("found");

        private final String column;

        Metric(String column) {
            this.column = column;
        }
    }

    private final ConnectionSource source;
    private final SqlDialect dialect;
    private final String server;

    public OreHistory(ConnectionSource source, SqlDialect dialect, String server) {
        this.source = source;
        this.dialect = dialect;
        this.server = server;
    }

    public void migrate() throws SQLException {
        new SchemaMigrator(source, dialect, System::currentTimeMillis).migrate("xray", List.of(Migration.of(
                1, "Mining totals and vein discoveries", schema("INTEGER PRIMARY KEY AUTOINCREMENT"),
                schema("BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY"))));
    }

    private static List<String> schema(String id) {
        String identity = "server_id VARCHAR(64) NOT NULL, player_uuid CHAR(36) NOT NULL, "
                + "player_name VARCHAR(32) NOT NULL, ore VARCHAR(48) NOT NULL";
        return List.of(
                "CREATE TABLE IF NOT EXISTS " + TOTALS + " (" + identity + ", mined BIGINT NOT NULL, found BIGINT NOT NULL, "
                        + "PRIMARY KEY (server_id, player_uuid, ore))",
                "CREATE TABLE IF NOT EXISTS " + DISCOVERIES + " (id " + id + ", " + identity
                        + ", found INT NOT NULL, observed_at BIGINT NOT NULL, world VARCHAR(255) NOT NULL, "
                        + "block_x INT NOT NULL, block_y INT NOT NULL, block_z INT NOT NULL, tnt INT NOT NULL)",
                "CREATE INDEX allium_xray_log ON " + DISCOVERIES + " (server_id, id)",
                "CREATE INDEX allium_xray_log_player ON " + DISCOVERIES + " (server_id, player_uuid, id)",
                "CREATE INDEX allium_xray_log_ore ON " + DISCOVERIES + " (server_id, ore, id)",
                "CREATE INDEX allium_xray_window ON " + DISCOVERIES + " (server_id, player_uuid, ore, observed_at)");
    }

    /** Saves the counters and discovery together, then reports the current rolling window. */
    public Window record(Mining mining, int windowSeconds) throws SQLException {
        try (Connection connection = source.connection()) {
            connection.setAutoCommit(false);
            try {
                increment(connection, mining);
                if (mining.found() > 0) insertDiscovery(connection, mining);
                Window window = mining.found() > 0 && windowSeconds > 0
                        ? window(connection, mining, windowSeconds) : new Window(mining.found(), mining.time());
                connection.commit();
                return window;
            } catch (SQLException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        }
    }

    private void increment(Connection connection, Mining mining) throws SQLException {
        String upsert = dialect == SqlDialect.SQLITE
                ? " ON CONFLICT(server_id, player_uuid, ore) DO UPDATE SET player_name=excluded.player_name, "
                        + "mined=mined+excluded.mined, found=found+excluded.found"
                : " ON DUPLICATE KEY UPDATE player_name=VALUES(player_name), mined=mined+VALUES(mined), found=found+VALUES(found)";
        try (var statement = connection.prepareStatement("INSERT INTO " + TOTALS
                + " (server_id, player_uuid, player_name, ore, mined, found) VALUES (?, ?, ?, ?, ?, ?)" + upsert)) {
            bindIdentity(statement, mining);
            statement.setInt(5, mining.mined());
            statement.setInt(6, mining.found());
            statement.executeUpdate();
        }
    }

    private void insertDiscovery(Connection connection, Mining mining) throws SQLException {
        try (var statement = connection.prepareStatement("INSERT INTO " + DISCOVERIES
                + " (server_id, player_uuid, player_name, ore, found, observed_at, world, block_x, block_y, block_z, tnt)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            bindIdentity(statement, mining);
            statement.setInt(5, mining.found());
            statement.setLong(6, mining.time());
            statement.setString(7, mining.site().world());
            statement.setInt(8, mining.site().x());
            statement.setInt(9, mining.site().y());
            statement.setInt(10, mining.site().z());
            statement.setInt(11, mining.tnt() ? 1 : 0);
            statement.executeUpdate();
        }
    }

    private void bindIdentity(PreparedStatement statement, Mining mining) throws SQLException {
        statement.setString(1, server);
        statement.setString(2, mining.player().toString());
        statement.setString(3, mining.name());
        statement.setString(4, mining.ore());
    }

    private Window window(Connection connection, Mining mining, int seconds) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT SUM(found), MIN(observed_at) FROM " + DISCOVERIES
                + " WHERE server_id=? AND player_uuid=? AND ore=? AND observed_at BETWEEN ? AND ?")) {
            statement.setString(1, server);
            statement.setString(2, mining.player().toString());
            statement.setString(3, mining.ore());
            statement.setLong(4, mining.time() - seconds * 1_000L);
            statement.setLong(5, mining.time());
            try (var result = statement.executeQuery()) {
                return result.next() ? new Window(result.getLong(1), result.getLong(2)) : new Window(0, mining.time());
            }
        }
    }

    public List<Count> stats(UUID player) throws SQLException {
        try (var connection = source.connection(); var statement = connection.prepareStatement("SELECT ore, mined, found FROM "
                + TOTALS + " WHERE server_id=? AND player_uuid=? ORDER BY mined DESC, ore")) {
            statement.setString(1, server);
            statement.setString(2, player.toString());
            try (var result = statement.executeQuery()) {
                var counts = new ArrayList<Count>();
                while (result.next()) counts.add(new Count(result.getString(1), result.getLong(2), result.getLong(3)));
                return List.copyOf(counts);
            }
        }
    }

    public Page<Discovery> log(UUID player, String ore, int page) throws SQLException {
        String filters = (player == null ? "" : " AND player_uuid=?") + (ore == null ? "" : " AND ore=?");
        try (var connection = source.connection(); var statement = connection.prepareStatement(
                "SELECT player_name, ore, found, observed_at, world, block_x, block_y, block_z, tnt FROM "
                        + DISCOVERIES + " WHERE server_id=?" + filters + " ORDER BY id DESC LIMIT ? OFFSET ?")) {
            statement.setString(1, server);
            int index = 2;
            if (player != null) statement.setString(index++, player.toString());
            if (ore != null) statement.setString(index++, ore);
            bindPage(statement, index, page);
            try (var result = statement.executeQuery()) {
                var entries = new ArrayList<Discovery>();
                while (result.next()) entries.add(new Discovery(result.getString(1), result.getString(2), result.getInt(3),
                        new Site(result.getString(5), result.getInt(6), result.getInt(7), result.getInt(8)),
                        result.getLong(4), result.getInt(9) != 0));
                return page(entries);
            }
        }
    }

    public Page<Ranking> top(Metric metric, String ore, int page) throws SQLException {
        String count = "SUM(" + metric.column + ")";
        try (var connection = source.connection(); var statement = connection.prepareStatement(
                "SELECT player_uuid, MAX(player_name), " + count + " AS amount FROM " + TOTALS
                        + " WHERE server_id=?" + (ore == null ? "" : " AND ore=?") + " GROUP BY player_uuid HAVING "
                        + count + ">0 ORDER BY amount DESC, player_uuid LIMIT ? OFFSET ?")) {
            statement.setString(1, server);
            int index = 2;
            if (ore != null) statement.setString(index++, ore);
            bindPage(statement, index, page);
            try (var result = statement.executeQuery()) {
                var entries = new ArrayList<Ranking>();
                while (result.next()) entries.add(new Ranking(UUID.fromString(result.getString(1)), result.getString(2), result.getLong(3)));
                return page(entries);
            }
        }
    }

    private static void bindPage(PreparedStatement statement, int index, int page) throws SQLException {
        if (page < 1) throw new IllegalArgumentException("page must be positive");
        statement.setInt(index, PAGE_SIZE + 1);
        statement.setLong(index + 1, (page - 1L) * PAGE_SIZE);
    }

    private static <T> Page<T> page(List<T> rows) {
        return new Page<>(List.copyOf(rows.subList(0, Math.min(rows.size(), PAGE_SIZE))), rows.size() > PAGE_SIZE);
    }
}
