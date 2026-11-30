package codes.castled.allium.importer;

import codes.castled.allium.economy.EconomyEngine;
import codes.castled.allium.economy.EconomyRequest;
import codes.castled.allium.economy.EconomyResult;
import codes.castled.allium.economy.EconomySchema;
import codes.castled.allium.economy.Money;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Imports a balance into an account that already exists because this server opened it with the
 * starting balance (on a join, or for a plugin that asked Vault to open accounts for every known
 * player) before the import ran. The starting balance was never the player's money: the imported
 * balance takes its place and whatever changed since is kept, so the account moves by
 * {@code imported - starting}. Only the first import to reach an account does this; once an import has
 * set it, other imports see an ordinary existing balance.
 *
 * <p>The money moves through {@link EconomyEngine}, journaled, with the import's ledger receipt written
 * in the same transaction, which also checks again that no other import has set the account.
 */
public final class OpeningBalances {

    /** What happened to one balance. */
    public enum Outcome { APPLIED, ADOPTED, REPLAYED, CONFLICT }

    /**
     * How a reviewed plan's reason starts when it replaces a starting balance. Only such records replace
     * one at apply time: an account that appeared after the review keeps its balance.
     */
    public static final String REPLACES_OPENING = "replaces the starting balance ";

    /** The plan's reason for replacing a starting balance of {@code grantMinor}, given the change since ({@code changeMinor}). */
    public static String reason(long grantMinor, long changeMinor) {
        return REPLACES_OPENING + new Money(grantMinor) + " the account opened with" + (changeMinor == 0 ? ""
                : "; its change since (" + (changeMinor > 0 ? "+" : "") + new Money(changeMinor) + ") is kept");
    }

    /** Whether a reviewed record's reason asks for its starting balance to be replaced. */
    public static boolean replacesOpening(String reason) {
        return reason != null && reason.startsWith(REPLACES_OPENING);
    }

    /** Runs inside the receipt's transaction, just before the receipt is written. */
    @FunctionalInterface
    public interface BeforeReceipt {
        void run(Connection c, Outcome outcome) throws SQLException;
    }

    private OpeningBalances() {
    }

    /**
     * Replaces {@code owner}'s starting balance with {@code imported}. Null when the account was not
     * opened with a starting balance or an import already set it: the caller then treats it as any
     * existing balance.
     *
     * @param source  the ledger source, e.g. {@code legacy-allium}
     * @param origin  the economy origin and actor, e.g. {@code import:legacy}
     */
    public static @Nullable Outcome replace(EconomyEngine engine, ImportLedger ledger, String source, String origin,
                                            String domain, String key, String payloadHash, UUID owner, Money imported,
                                            String runId, @Nullable BeforeReceipt before) throws SQLException {
        Long grant = openingGrant(ledger, owner);
        if (grant == null) return null;
        long delta = Math.subtractExact(imported.minor(), grant);
        if (delta == 0) {
            return ledger.transaction(c -> {
                var recorded = ledger.hash(c, source, domain, key);
                if (recorded.isPresent()) return recorded.get().equals(payloadHash) ? Outcome.REPLAYED : Outcome.CONFLICT;
                if (importedBefore(c, owner, null)) return Outcome.CONFLICT;
                if (before != null) before.run(c, Outcome.ADOPTED);
                ledger.record(c, source, domain, key, payloadHash, Outcome.ADOPTED.name(), runId);
                return Outcome.ADOPTED;
            });
        }
        UUID operation = UUID.nameUUIDFromBytes(("Allium-IMPORT-OPENING:" + source + ":" + owner).getBytes(StandardCharsets.US_ASCII));
        EconomyRequest.Kind kind = delta > 0 ? EconomyRequest.Kind.DEPOSIT : EconomyRequest.Kind.WITHDRAW;
        var mutation = engine.execute(engine.request(operation, origin, "opening:" + owner, kind, origin, owner, null,
                new Money(Math.abs(delta))), c -> receipt(c, ledger, source, domain, key, payloadHash, owner, operation, runId, before));
        if (mutation instanceof EconomyResult.Committed) return Outcome.APPLIED;
        if (mutation instanceof EconomyResult.Rejected rejected && "INSUFFICIENT_FUNDS".equals(rejected.reason())) {
            // More of the starting balance was spent than the imported balance covers: the account ends empty.
            UUID empty = UUID.nameUUIDFromBytes(("Allium-IMPORT-OPENING-EMPTY:" + source + ":" + owner).getBytes(StandardCharsets.US_ASCII));
            var emptied = engine.execute(engine.request(empty, origin, "opening-empty:" + owner, EconomyRequest.Kind.ADMIN_SET,
                    origin, owner, null, new Money(0)), c -> receipt(c, ledger, source, domain, key, payloadHash, owner, empty, runId, before));
            if (emptied instanceof EconomyResult.Committed) return Outcome.APPLIED;
        }
        return ledger.transaction(c -> {
            var recorded = ledger.hash(c, source, domain, key);
            return recorded.isPresent() && recorded.get().equals(payloadHash) ? Outcome.REPLAYED : Outcome.CONFLICT;
        });
    }

    private static boolean receipt(Connection c, ImportLedger ledger, String source, String domain, String key, String payloadHash,
                                   UUID owner, UUID operation, String runId, @Nullable BeforeReceipt before) throws SQLException {
        if (ledger.hash(c, source, domain, key).isPresent()) return false;
        if (importedBefore(c, owner, operation)) return false;
        if (before != null) before.run(c, Outcome.APPLIED);
        ledger.record(c, source, domain, key, payloadHash, Outcome.APPLIED.name(), runId);
        return true;
    }

    /** The starting balance {@code owner}'s account was opened with; null when it was not, or an import set it since. */
    static @Nullable Long openingGrant(ImportLedger ledger, UUID owner) throws SQLException {
        return ledger.transaction(c -> {
            try (var statement = c.prepareStatement("SELECT amount_minor FROM " + EconomySchema.OPERATIONS
                    + " WHERE kind = 'OPEN' AND state = 'COMMITTED' AND source_uuid = ?")) {
                statement.setString(1, owner.toString());
                try (var row = statement.executeQuery()) {
                    if (!row.next()) return null;
                    long grant = row.getLong(1);
                    return importedBefore(c, owner, null) ? null : grant;
                }
            }
        });
    }

    /** Whether an import (an {@code import:} origin) has changed {@code owner}'s account, other than {@code except}. */
    static boolean importedBefore(Connection c, UUID owner, @Nullable UUID except) throws SQLException {
        try (var statement = c.prepareStatement("SELECT o.operation_id FROM " + EconomySchema.ENTRIES + " e JOIN "
                + EconomySchema.OPERATIONS + " o ON o.operation_id = e.operation_id WHERE e.account_uuid = ? AND o.origin LIKE 'import:%'")) {
            statement.setString(1, owner.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    if (except == null || !except.toString().equals(rows.getString(1))) return true;
                }
            }
        }
        return false;
    }
}
