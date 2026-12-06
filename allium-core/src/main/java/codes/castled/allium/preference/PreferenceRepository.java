package codes.castled.allium.preference;

import codes.castled.allium.storage.ConnectionSource;
import codes.castled.allium.storage.Migration;
import codes.castled.allium.storage.SchemaMigrator;
import codes.castled.allium.storage.SqlDialect;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * JDBC storage for {@link StoredPreferences}, one row per UUID, on SQLite or MySQL.
 *
 * <p>A write is a field-level patch: it updates only the columns in the {@link PreferenceChange}
 * (inserting the row first if needed) and increments {@code version}, in one transaction. Two
 * sessions changing different fields of one player therefore never overwrite each other, and
 * nothing here ever writes a default: unset columns stay {@code NULL}.
 */
public final class PreferenceRepository {

    public static final String COMPONENT = "preferences";
    public static final String TABLE = "allium_preferences";
    static final String TOGGLES = "allium_preference_toggles";

    private static final String CREATE = "CREATE TABLE IF NOT EXISTS " + TABLE + " ("
            + "uuid CHAR(36) NOT NULL PRIMARY KEY, "
            + "accept_messages BOOLEAN NULL, "
            + "accept_payments BOOLEAN NULL, "
            + "accept_teleport_requests BOOLEAN NULL, "
            + "message_sound_volume DOUBLE NULL, "
            + "message_sound_restore DOUBLE NULL, "
            + "version BIGINT NOT NULL, "
            + "updated_at BIGINT NOT NULL)";
    private static final String CREATE_TOGGLES = "CREATE TABLE IF NOT EXISTS " + TOGGLES + " ("
            + "uuid CHAR(36) NOT NULL, toggle_id VARCHAR(128) NOT NULL, enabled BOOLEAN NOT NULL, "
            + "PRIMARY KEY (uuid, toggle_id))";

    /** Schema history; append only. */
    public static final List<Migration> MIGRATIONS = List.of(
            Migration.of(1, "create " + TABLE, List.of(CREATE), List.of(CREATE)),
            Migration.of(2, "add social spy preference",
                    List.of("ALTER TABLE " + TABLE + " ADD COLUMN social_spy BOOLEAN NULL"),
                    List.of("ALTER TABLE " + TABLE + " ADD COLUMN social_spy BOOLEAN NULL")),
            Migration.of(3, "add pay confirm and tp auto preferences",
                    List.of("ALTER TABLE " + TABLE + " ADD COLUMN pay_confirm BOOLEAN NULL",
                            "ALTER TABLE " + TABLE + " ADD COLUMN tp_auto BOOLEAN NULL"),
                    List.of("ALTER TABLE " + TABLE + " ADD COLUMN pay_confirm BOOLEAN NULL",
                            "ALTER TABLE " + TABLE + " ADD COLUMN tp_auto BOOLEAN NULL")),
            Migration.of(4, "add pvp enabled preference",
                    List.of("ALTER TABLE " + TABLE + " ADD COLUMN pvp_enabled BOOLEAN NULL"),
                    List.of("ALTER TABLE " + TABLE + " ADD COLUMN pvp_enabled BOOLEAN NULL")),
            Migration.of(5, "add sparse toggle overrides", List.of(CREATE_TOGGLES), List.of(CREATE_TOGGLES)));

    private volatile codes.castled.allium.economy.EconomyCoordinator economyCoordinator;
    public void coordinateWritesWith(codes.castled.allium.economy.EconomyCoordinator coordinator) { this.economyCoordinator=coordinator; }

    private final ConnectionSource connections;
    private final SqlDialect dialect;
    private final LongSupplier clock;

    public PreferenceRepository(ConnectionSource connections, SqlDialect dialect, LongSupplier clock) {
        this.connections = connections;
        this.dialect = dialect;
        this.clock = clock;
    }

    public SqlDialect dialect() {
        return dialect;
    }

    /** @return the schema version after migrating */
    public int migrate() throws SQLException {
        return new SchemaMigrator(connections, dialect, clock).migrate(COMPONENT, MIGRATIONS);
    }

    public Optional<StoredPreferences> load(UUID uuid) throws SQLException {
        try (Connection connection = connections.connection()) {
            return load(connection, uuid);
        }
    }

    private static Optional<StoredPreferences> load(Connection connection, UUID uuid) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement("SELECT accept_messages, accept_payments, "
                + "accept_teleport_requests, message_sound_volume, message_sound_restore, social_spy, "
                + "pay_confirm, tp_auto, pvp_enabled, version, t.toggle_id, t.enabled FROM " + TABLE + " p "
                + "LEFT JOIN " + TOGGLES + " t ON p.uuid = t.uuid WHERE p.uuid = ?")) {
            select.setString(1, uuid.toString());
            try (ResultSet row = select.executeQuery()) {
                if (!row.next()) {
                    return Optional.empty();
                }
                StoredPreferences baseline = new StoredPreferences(uuid, bool(row, 1), bool(row, 2), bool(row, 3),
                        dbl(row, 4), dbl(row, 5), bool(row, 6), bool(row, 7), bool(row, 8), bool(row, 9), row.getLong(10));
                String id = row.getString(11);
                if (id == null) return Optional.of(baseline);
                Map<String, Boolean> overrides = new HashMap<>();
                do {
                    overrides.put(row.getString(11), row.getBoolean(12));
                } while (row.next());
                return Optional.of(new StoredPreferences(uuid, baseline.acceptMessages(), baseline.acceptPayments(),
                        baseline.acceptTeleportRequests(), baseline.messageSoundVolume(), baseline.messageSoundRestore(),
                        baseline.socialSpy(), baseline.payConfirm(), baseline.tpAuto(), baseline.pvpEnabled(),
                        baseline.version(), overrides));
            }
        }
    }

    /** Applies a patch on the caller's active transaction connection without committing or rolling back. */
    public StoredPreferences apply(Connection connection, UUID uuid, PreferenceChange change) throws SQLException {
        if (change.isEmpty()) {
            return load(connection, uuid).orElse(StoredPreferences.empty(uuid));
        }
        List<Map.Entry<PreferenceKey, Optional<Object>>> entries = new ArrayList<>(change.entries().entrySet());
        if (update(connection, uuid, entries) == 0) {
            insert(connection, uuid, entries);
        }
        writeToggles(connection, uuid, change.toggles());
        return load(connection, uuid).orElseThrow(() -> new SQLException("row vanished after write"));
    }

    /** Applies a patch and returns the row as stored afterwards. */
    public StoredPreferences apply(UUID uuid, PreferenceChange change) throws SQLException {
        var coordinator=economyCoordinator;
        return coordinator==null?applyDirect(uuid, change):coordinator.call(()->applyDirect(uuid, change));
    }

    public record CommittedChange(StoredPreferences before, StoredPreferences after) {}

    /** Reads and writes while holding the player's row lock, including on a shared MySQL database. */
    public CommittedChange compute(UUID uuid, Function<StoredPreferences, PreferenceChange> decide) throws SQLException {
        var coordinator = economyCoordinator;
        return coordinator == null ? computeDirect(uuid, decide) : coordinator.call(() -> computeDirect(uuid, decide));
    }

    private CommittedChange computeDirect(UUID uuid, Function<StoredPreferences, PreferenceChange> decide) throws SQLException {
        try (Connection connection = connections.connection()) {
            boolean auto = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                String ensureRow = "INSERT INTO " + TABLE + " (uuid, version, updated_at) VALUES (?, 0, ?) "
                        + (dialect == SqlDialect.SQLITE ? "ON CONFLICT(uuid) DO NOTHING" : "ON DUPLICATE KEY UPDATE uuid = uuid");
                try (PreparedStatement statement = connection.prepareStatement(ensureRow)) {
                    statement.setString(1, uuid.toString());
                    statement.setLong(2, clock.getAsLong());
                    statement.executeUpdate();
                }
                StoredPreferences before = load(connection, uuid).orElseThrow();
                StoredPreferences after = apply(connection, uuid, decide.apply(before));
                connection.commit();
                return new CommittedChange(before, after);
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            } finally {
                connection.setAutoCommit(auto);
            }
        }
    }

    private StoredPreferences applyDirect(UUID uuid, PreferenceChange change) throws SQLException {
        if (change.isEmpty()) {
            return load(uuid).orElse(StoredPreferences.empty(uuid));
        }
        List<Map.Entry<PreferenceKey, Optional<Object>>> entries = new ArrayList<>(change.entries().entrySet());
        try (Connection connection = connections.connection()) {
            boolean auto = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                if (update(connection, uuid, entries) == 0) {
                    try {
                        insert(connection, uuid, entries);
                    } catch (SQLException duplicate) {
                        // Another session inserted the row first: update it instead.
                        connection.rollback();
                        if (update(connection, uuid, entries) == 0) {
                            throw duplicate;
                        }
                    }
                }
                writeToggles(connection, uuid, change.toggles());
                StoredPreferences stored = load(connection, uuid).orElseThrow(() -> new SQLException("row vanished after write"));
                connection.commit();
                return stored;
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(auto);
            }
        }
    }

    private void writeToggles(Connection connection, UUID uuid, Map<String, Optional<Boolean>> toggles) throws SQLException {
        for (var entry : toggles.entrySet()) {
            boolean set = entry.getValue().isPresent();
            String sql = set
                    ? "INSERT INTO " + TOGGLES + " (uuid, toggle_id, enabled) VALUES (?, ?, ?) "
                        + (dialect == SqlDialect.SQLITE ? "ON CONFLICT(uuid, toggle_id) DO UPDATE SET enabled = excluded.enabled"
                            : "ON DUPLICATE KEY UPDATE enabled = VALUES(enabled)")
                    : "DELETE FROM " + TOGGLES + " WHERE uuid = ? AND toggle_id = ?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, uuid.toString());
                statement.setString(2, entry.getKey());
                if (set) statement.setBoolean(3, entry.getValue().get());
                statement.executeUpdate();
            }
        }
    }

    private int update(Connection connection, UUID uuid, List<Map.Entry<PreferenceKey, Optional<Object>>> entries) throws SQLException {
        StringBuilder sql = new StringBuilder("UPDATE " + TABLE + " SET ");
        for (Map.Entry<PreferenceKey, Optional<Object>> e : entries) {
            sql.append(e.getKey().column()).append(" = ?, ");
        }
        sql.append("version = version + 1, updated_at = ? WHERE uuid = ?");
        try (PreparedStatement update = connection.prepareStatement(sql.toString())) {
            int i = 1;
            for (Map.Entry<PreferenceKey, Optional<Object>> e : entries) {
                bind(update, i++, e.getKey(), e.getValue().orElse(null));
            }
            update.setLong(i++, clock.getAsLong());
            update.setString(i, uuid.toString());
            return update.executeUpdate();
        }
    }

    private void insert(Connection connection, UUID uuid, List<Map.Entry<PreferenceKey, Optional<Object>>> entries) throws SQLException {
        StringBuilder columns = new StringBuilder("uuid");
        StringBuilder values = new StringBuilder("?");
        for (Map.Entry<PreferenceKey, Optional<Object>> e : entries) {
            columns.append(", ").append(e.getKey().column());
            values.append(", ?");
        }
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO " + TABLE + " (" + columns
                + ", version, updated_at) VALUES (" + values + ", 1, ?)")) {
            int i = 1;
            insert.setString(i++, uuid.toString());
            for (Map.Entry<PreferenceKey, Optional<Object>> e : entries) {
                bind(insert, i++, e.getKey(), e.getValue().orElse(null));
            }
            insert.setLong(i, clock.getAsLong());
            insert.executeUpdate();
        }
    }

    private static void bind(PreparedStatement statement, int index, PreferenceKey key, Object value) throws SQLException {
        if (key.kind() == PreferenceKey.Kind.BOOLEAN) {
            if (value == null) statement.setNull(index, Types.BOOLEAN);
            else statement.setBoolean(index, (Boolean) value);
        } else {
            if (value == null) statement.setNull(index, Types.DOUBLE);
            else statement.setDouble(index, (Double) value);
        }
    }

    private static Boolean bool(ResultSet row, int column) throws SQLException {
        boolean value = row.getBoolean(column);
        return row.wasNull() ? null : value;
    }

    private static Double dbl(ResultSet row, int column) throws SQLException {
        double value = row.getDouble(column);
        return row.wasNull() ? null : value;
    }
}
