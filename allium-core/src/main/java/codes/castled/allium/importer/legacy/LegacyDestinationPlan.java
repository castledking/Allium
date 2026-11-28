package codes.castled.allium.importer.legacy;

import codes.castled.allium.economy.EconomySettings;
import codes.castled.allium.economy.Money;
import codes.castled.allium.importer.legacy.LegacyAlliumSnapshot.BalanceRow;
import codes.castled.allium.importer.legacy.LegacyAlliumSnapshot.HomeRow;
import codes.castled.allium.importer.legacy.LegacyAlliumSnapshot.LogoutRow;
import codes.castled.allium.importer.legacy.LegacyAlliumSnapshot.MailRow;
import codes.castled.allium.importer.legacy.LegacyAlliumSnapshot.MaxHomesRow;
import codes.castled.allium.importer.legacy.LegacyAlliumSnapshot.NameRow;
import codes.castled.allium.importer.legacy.LegacyAlliumSnapshot.NoteRow;
import codes.castled.allium.importer.legacy.LegacyAlliumSnapshot.Point;
import codes.castled.allium.importer.legacy.LegacyAlliumSnapshot.PvpRow;
import codes.castled.allium.importer.legacy.LegacyAlliumSnapshot.WarpRow;
import codes.castled.allium.teleport.SavedLocation;
import codes.castled.allium.travel.HomePolicy;
import codes.castled.allium.travel.TravelNames;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The reviewed plan for importing a legacy Allium snapshot's homes, warps and logout positions:
 * one record per natural key with what will happen to it and why. Pure: the caller supplies the
 * world map and what the destination and the import ledger already hold.
 *
 * <ul>
 *   <li>Names follow Allium's rules (1-32 ASCII letters, digits, {@code _} or {@code -},
 *       lowercase). A name that does not fit, or two legacy names of one owner that become the
 *       same name, block those records instead of being guessed.</li>
 *   <li>Worlds resolve through the world map; an unknown world blocks the record, never
 *       substituting another world.</li>
 *   <li>An existing destination with the same location is {@code PRESENT} (recorded in the
 *       ledger, nothing written); a different one is a {@code CONFLICT} left as it is. A logout
 *       position already saved by this server is newer than legacy's and is kept.</li>
 *   <li>A ledger entry with the same payload is {@code REPLAYED}; with a different payload it is a
 *       {@code CONFLICT}.</li>
 *   <li>A balance replaces the starting balance an account was opened with (by a join, or by a plugin
 *       asking Vault to open accounts for every known player) as long as no import has set the account
 *       yet: the account ends with the legacy balance plus whatever changed since it opened. Other
 *       accounts with a different balance are a {@code CONFLICT} left as they are.</li>
 *   <li>Player names fill in accounts this server has no name for; a name it already knows is kept.</li>
 * </ul>
 */
public final class LegacyDestinationPlan {

    /** The ledger's source name for every legacy Allium record. */
    public static final String SOURCE = "legacy-allium";
    static final double HORIZONTAL_LIMIT = 30_000_000;

    public enum Domain { HOME, WARP, LOGOUT, BALANCE, NOTE, MAIL, PVP, NAME;
        public String id() { return name().toLowerCase(java.util.Locale.ROOT); }
    }

    public enum Status { IMPORT, PRESENT, REPLAYED, CONFLICT, BLOCKED, SKIPPED }

    /**
     * An account this server holds. {@code openingGrantMinor} is the starting balance it was opened with
     * (null when it was not opened that way, e.g. by an earlier import), and {@code imported} whether any
     * import has already set it.
     */
    public record ExistingAccount(long balanceMinor, long reservedMinor, @Nullable Long openingGrantMinor, boolean imported) {
        public ExistingAccount(long balanceMinor, long reservedMinor) {
            this(balanceMinor, reservedMinor, null, false);
        }

        /** Whether an imported balance may take the place of the starting balance this account opened with. */
        public boolean replaceableOpening() {
            return openingGrantMinor != null && !imported && reservedMinor == 0;
        }
    }

    public record NotePayload(String actorName, String reason, long createdAt) {}

    public record MailPayload(@Nullable UUID senderUuid, String senderName, String body, boolean unread,
                              long createdAt, String sourceRef) {}

    /**
     * @param key        the ledger key: {@code <owner>/<name>} for homes, the name for warps, the
     *                   owner for logout positions and balances, {@code <owner>:<id>} for notes and mail
     * @param legacy     where the record came from, for the report
     * @param location   the destination, when the world resolved
     */
    public record Record(Domain domain, String key, Status status, String reason, String payloadHash,
                         UUID owner, String name, SavedLocation location, String legacy,
                         @Nullable Money money, @Nullable NotePayload note, @Nullable MailPayload mail,
                         @Nullable Boolean pvpEnabled, long seenAt) {
        public Record(Domain domain, String key, Status status, String reason, String payloadHash,
                      UUID owner, String name, SavedLocation location, String legacy,
                      @Nullable Money money, @Nullable NotePayload note, @Nullable MailPayload mail,
                      @Nullable Boolean pvpEnabled) {
            this(domain, key, status, reason, payloadHash, owner, name, location, legacy, money, note, mail, pvpEnabled, 0L);
        }

        public Record(Domain domain, String key, Status status, String reason, String payloadHash,
                      UUID owner, String name, SavedLocation location, String legacy,
                      @Nullable Money money, @Nullable NotePayload note, @Nullable MailPayload mail) {
            this(domain, key, status, reason, payloadHash, owner, name, location, legacy, money, note, mail, null);
        }

        public Record(Domain domain, String key, Status status, String reason, String payloadHash,
                      UUID owner, String name, SavedLocation location, String legacy) {
            this(domain, key, status, reason, payloadHash, owner, name, location, legacy, null, null, null, null);
        }
    }

    public record ResolvedWorld(UUID id, String name) {
    }

    @FunctionalInterface
    public interface Worlds {
        Optional<ResolvedWorld> resolve(String legacyName);
    }

    /** What the destination and the ledger hold before the import. */
    public record Destination(Map<UUID, Map<String, SavedLocation>> homes, Map<String, SavedLocation> warps,
                              Map<UUID, SavedLocation> logouts, Map<UUID, ExistingAccount> balances,
                              Set<String> noteFingerprints, Set<String> mailSourceRefs,
                              Map<UUID, Boolean> pvpPreferences, Map<String, String> ledger, Map<UUID, String> names) {
        public Destination(Map<UUID, Map<String, SavedLocation>> homes, Map<String, SavedLocation> warps,
                           Map<UUID, SavedLocation> logouts, Map<UUID, ExistingAccount> balances,
                           Set<String> noteFingerprints, Set<String> mailSourceRefs,
                           Map<UUID, Boolean> pvpPreferences, Map<String, String> ledger) {
            this(homes, warps, logouts, balances, noteFingerprints, mailSourceRefs, pvpPreferences, ledger, Map.of());
        }

        public Destination(Map<UUID, Map<String, SavedLocation>> homes, Map<String, SavedLocation> warps,
                           Map<UUID, SavedLocation> logouts, Map<UUID, ExistingAccount> balances,
                           Set<String> noteFingerprints, Set<String> mailSourceRefs, Map<String, String> ledger) {
            this(homes, warps, logouts, balances, noteFingerprints, mailSourceRefs, Map.of(), ledger);
        }

        public Destination(Map<UUID, Map<String, SavedLocation>> homes, Map<String, SavedLocation> warps,
                           Map<UUID, SavedLocation> logouts, Map<String, String> ledger) {
            this(homes, warps, logouts, Map.of(), Set.of(), Set.of(), Map.of(), ledger);
        }

        public static Destination empty() {
            return new Destination(Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), Set.of(), Map.of(), Map.of());
        }

        static String ledgerKey(Domain domain, String key) {
            return domain.id() + ":" + key;
        }
    }

    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final List<Record> records;
    private final List<MaxHomesRow> overrides;

    private LegacyDestinationPlan(List<Record> records, List<MaxHomesRow> overrides) {
        this.records = List.copyOf(records);
        this.overrides = List.copyOf(overrides);
    }

    public List<Record> records() {
        return records;
    }

    /** Staff-set legacy limits, for the {@code homes.staff-overrides} snippet (never applied automatically). */
    public List<MaxHomesRow> overrides() {
        return overrides;
    }

    public Map<Status, Long> counts(Domain domain) {
        Map<Status, Long> out = new EnumMap<>(Status.class);
        for (Status status : Status.values()) out.put(status, 0L);
        for (Record r : records) if (r.domain() == domain) out.merge(r.status(), 1L, Long::sum);
        return out;
    }

    /** Identifies the reviewed plan: apply refuses when the plan it would run differs. */
    public String sha256() {
        StringBuilder text = new StringBuilder();
        records.stream().sorted(Comparator.comparing((Record r) -> r.domain().ordinal()).thenComparing(Record::key).thenComparing(Record::legacy))
                .forEach(r -> text.append(r.domain().id()).append('|').append(r.key()).append('|').append(r.status()).append('|')
                        .append(r.payloadHash()).append('|').append(r.reason()).append('\n'));
        for (MaxHomesRow row : overrides) text.append("limit|").append(row.owner()).append('|').append(row.maxHomes()).append('\n');
        return sha256(text.toString());
    }

    public static LegacyDestinationPlan build(LegacyAlliumSnapshot snapshot, Worlds worlds, Destination destination) {
        return build(snapshot, worlds, destination, System.currentTimeMillis(), null);
    }

    public static LegacyDestinationPlan build(LegacyAlliumSnapshot snapshot, Worlds worlds, Destination destination,
                                              long nowMillis, @Nullable EconomySettings balanceSettings) {
        List<Record> out = new ArrayList<>();
        planHomes(snapshot, worlds, destination, out);
        for (var row : snapshot.supersededHomes()) {
            out.add(new Record(Domain.HOME, row.owner() + "/" + row.name() + "#" + row.id(), Status.SKIPPED,
                    "superseded by newer row " + row.keptId(), "", null, row.name(), null, "player_locations id " + row.id()));
        }
        planWarps(snapshot, worlds, destination, out);
        planLogouts(snapshot, worlds, destination, out);
        planBalances(snapshot, destination, balanceSettings, out);
        planNotes(snapshot, destination, nowMillis, out);
        planMail(snapshot, destination, nowMillis, out);
        planPvp(snapshot, destination, out);
        planNames(snapshot, destination, out);
        List<MaxHomesRow> limits = snapshot.maxHomes().stream().filter(r -> r.maxHomes() >= 1 && uuid(r.owner()) != null).toList();
        return new LegacyDestinationPlan(out, limits);
    }

    /** Account names for accounts this server has none for; ones it knows are kept. */
    private static void planNames(LegacyAlliumSnapshot snapshot, Destination destination, List<Record> out) {
        for (NameRow row : snapshot.names()) {
            String legacy = "player_data " + row.owner() + " (name " + row.name() + ")";
            UUID owner = uuid(row.owner());
            String name = row.name() == null ? "" : row.name().trim();
            if (owner == null) {
                out.add(blocked(Domain.NAME, String.valueOf(row.owner()), "invalid player UUID", null, null, legacy));
                continue;
            }
            String key = owner.toString();
            if (!codes.castled.allium.naming.NameCache.isValidName(name)) {
                out.add(blocked(Domain.NAME, key, "not a Minecraft account name: " + name, owner, null, legacy));
                continue;
            }
            String hash = sha256("name|" + key + "|" + name);
            String ledgered = destination.ledger().get(Destination.ledgerKey(Domain.NAME, key));
            Status status;
            String reason;
            if (ledgered != null) {
                status = ledgered.equals(hash) ? Status.REPLAYED : Status.SKIPPED;
                reason = status == Status.REPLAYED ? "already imported" : "a different name was imported earlier";
            } else {
                String existing = destination.names().get(owner);
                if (existing == null) {
                    status = Status.IMPORT;
                    reason = "";
                } else if (existing.equalsIgnoreCase(name)) {
                    status = Status.PRESENT;
                    reason = "already recorded";
                } else {
                    status = Status.SKIPPED;
                    reason = "this server knows a newer name (" + existing + ")";
                }
            }
            out.add(new Record(Domain.NAME, key, status, reason, hash, owner, name, null, legacy,
                    null, null, null, null, row.lastSeen()));
        }
    }

    private static void planPvp(LegacyAlliumSnapshot snapshot, Destination destination, List<Record> out) {
        for (PvpRow row : snapshot.pvpPreferences()) {
            String legacy = "player_data " + row.owner() + " (pvp_enabled=" + row.pvpEnabled() + ")";
            UUID owner = uuid(row.owner());
            if (owner == null) {
                out.add(blocked(Domain.PVP, String.valueOf(row.owner()), "invalid player UUID", null, null, legacy));
                continue;
            }
            String key = owner.toString();
            String hash = sha256("pvp|" + key + "|" + row.pvpEnabled());
            String ledgered = destination.ledger().get(Destination.ledgerKey(Domain.PVP, key));
            Status status;
            String reason;
            if (ledgered != null) {
                status = ledgered.equals(hash) ? Status.REPLAYED : Status.CONFLICT;
                reason = status == Status.REPLAYED ? "already imported" : "imported earlier with different PvP state";
            } else {
                Boolean existing = destination.pvpPreferences().get(owner);
                if (existing == null) {
                    status = Status.IMPORT;
                    reason = "";
                } else if (existing.booleanValue() == row.pvpEnabled()) {
                    status = Status.PRESENT;
                    reason = "matches existing PvP preference";
                } else {
                    status = Status.CONFLICT;
                    reason = "player already has different PvP preference; existing kept";
                }
            }
            out.add(new Record(Domain.PVP, key, status, reason, hash, owner, null, null, legacy,
                    null, null, null, row.pvpEnabled()));
        }
    }

    private static void planBalances(LegacyAlliumSnapshot snapshot, Destination destination,
                                     @Nullable EconomySettings balanceSettings, List<Record> out) {
        for (BalanceRow row : snapshot.balances()) {
            String legacy = "player_balances " + row.owner() + " (" + row.balanceRaw() + ")";
            UUID owner = uuid(row.owner());
            if (owner == null) {
                out.add(blocked(Domain.BALANCE, String.valueOf(row.owner()), "invalid player UUID", null, null, legacy));
                continue;
            }
            Money parsed;
            try {
                parsed = Money.parse(row.balanceRaw(), true);
            } catch (IllegalArgumentException | ArithmeticException bad) {
                out.add(blocked(Domain.BALANCE, owner.toString(), "malformed balance: " + row.balanceRaw(), owner, null, legacy));
                continue;
            }
            if (balanceSettings != null && (parsed.compareTo(balanceSettings.minimum()) < 0
                    || parsed.compareTo(balanceSettings.maximum()) > 0)) {
                out.add(blocked(Domain.BALANCE, owner.toString(), "balance " + row.balanceRaw() + " outside configured bounds",
                        owner, null, legacy));
                continue;
            }
            String key = owner.toString();
            String hash = sha256("balance|" + key + "|" + parsed.minor());
            String ledgered = destination.ledger().get(Destination.ledgerKey(Domain.BALANCE, key));
            Status status;
            String reason;
            if (ledgered != null) {
                status = ledgered.equals(hash) ? Status.REPLAYED : Status.CONFLICT;
                reason = status == Status.REPLAYED ? "already imported" : "imported earlier with different balance";
            } else if (balanceSettings == null) {
                status = Status.BLOCKED;
                reason = "Allium economy is unavailable";
            } else {
                ExistingAccount existing = destination.balances().get(owner);
                if (existing == null) {
                    status = Status.IMPORT;
                    reason = "";
                } else if (existing.reservedMinor() > 0) {
                    status = Status.CONFLICT;
                    reason = "account has active reservation holds";
                } else if (existing.replaceableOpening()) {
                    long change = existing.balanceMinor() - existing.openingGrantMinor();
                    if (change == 0 && existing.balanceMinor() == parsed.minor()) {
                        status = Status.PRESENT;
                        reason = "matches the starting balance the account opened with";
                    } else {
                        status = Status.IMPORT;
                        reason = codes.castled.allium.importer.OpeningBalances.reason(existing.openingGrantMinor(), change);
                    }
                } else if (existing.balanceMinor() == parsed.minor()) {
                    status = Status.PRESENT;
                    reason = "matches existing balance";
                } else {
                    status = Status.CONFLICT;
                    reason = "account already has different balance; existing kept";
                }
            }
            out.add(new Record(Domain.BALANCE, key, status, reason, hash, owner, null, null, legacy, parsed, null, null));
        }
    }

    private static void planNotes(LegacyAlliumSnapshot snapshot, Destination destination, long nowMillis, List<Record> out) {
        for (NoteRow row : snapshot.staffNotes()) {
            String legacy = "player_notes id " + row.id();
            UUID owner = uuid(row.playerUuid());
            if (owner == null) {
                out.add(blocked(Domain.NOTE, row.playerUuid() + ":" + row.id(), "invalid player UUID", null, null, legacy));
                continue;
            }
            String text = row.note() == null ? "" : row.note().trim();
            if (text.isEmpty()) {
                out.add(new Record(Domain.NOTE, owner + ":" + row.id(), Status.SKIPPED, "empty staff note",
                        "", owner, null, null, legacy));
                continue;
            }
            if (text.length() > 256) text = text.substring(0, 256);
            String actor = (row.staffUuid() != null && !row.staffUuid().isBlank())
                    ? "legacy:" + row.staffUuid().trim() : "legacy:staff";
            if (actor.length() > 64) actor = actor.substring(0, 64);
            long createdAt = row.createdAt() > 0L ? row.createdAt() : nowMillis;
            String key = owner + ":" + row.id();
            String hash = sha256("note|" + key + "|" + actor + "|" + createdAt + "|" + text);
            String ledgered = destination.ledger().get(Destination.ledgerKey(Domain.NOTE, key));
            Status status;
            String reason;
            if (ledgered != null) {
                status = ledgered.equals(hash) ? Status.REPLAYED : Status.CONFLICT;
                reason = status == Status.REPLAYED ? "already imported" : "imported earlier with different note";
            } else if (destination.noteFingerprints().contains(owner + "|" + createdAt + "|" + text)) {
                status = Status.PRESENT;
                reason = "matching note already present";
            } else {
                status = Status.IMPORT;
                reason = "";
            }
            out.add(new Record(Domain.NOTE, key, status, reason, hash, owner, null, null, legacy,
                    null, new NotePayload(actor, text, createdAt), null));
        }
    }

    private static void planMail(LegacyAlliumSnapshot snapshot, Destination destination, long nowMillis, List<Record> out) {
        for (MailRow row : snapshot.mailMessages()) {
            String legacy = "mail_messages id " + row.id();
            UUID owner = uuid(row.recipient());
            if (owner == null) {
                out.add(blocked(Domain.MAIL, row.recipient() + ":" + row.id(), "invalid recipient UUID", null, null, legacy));
                continue;
            }
            String body = row.message() == null ? "" : row.message().trim();
            if (body.isEmpty()) {
                out.add(new Record(Domain.MAIL, owner + ":" + row.id(), Status.SKIPPED, "empty mail body",
                        "", owner, null, null, legacy));
                continue;
            }
            UUID senderUuid = uuid(row.sender());
            String senderName = (row.senderName() != null && !row.senderName().isBlank()) ? row.senderName().trim() : "Legacy";
            if (senderName.length() > 32) senderName = senderName.substring(0, 32);
            long createdAt = row.sentAt() > 0L ? row.sentAt() : nowMillis;
            String hash = sha256("mail|" + owner + "|" + row.id() + "|" + senderUuid + "|" + senderName
                    + "|" + row.read() + "|" + createdAt + "|" + body);
            String sourceRef = "legacy-h2:" + owner + ":" + row.id() + ":" + hash.substring(0, 16);
            String key = sourceRef;
            String ledgered = destination.ledger().get(Destination.ledgerKey(Domain.MAIL, key));
            Status status;
            String reason;
            if (ledgered != null) {
                status = ledgered.equals(hash) ? Status.REPLAYED : Status.CONFLICT;
                reason = status == Status.REPLAYED ? "already imported" : "imported earlier with different mail";
            } else if (destination.mailSourceRefs().contains(sourceRef)) {
                status = Status.PRESENT;
                reason = "mail source_ref already present";
            } else {
                status = Status.IMPORT;
                reason = "";
            }
            out.add(new Record(Domain.MAIL, key, status, reason, hash, owner, null, null, legacy,
                    null, null, new MailPayload(senderUuid, senderName, body, !row.read(), createdAt, sourceRef)));
        }
    }

    private static void planHomes(LegacyAlliumSnapshot snapshot, Worlds worlds, Destination destination, List<Record> out) {
        // Group by owner and Allium name first: two legacy spellings of one name are a collision.
        Map<String, List<HomeRow>> byKey = new LinkedHashMap<>();
        List<HomeRow> rows = new ArrayList<>(snapshot.homes());
        rows.sort(Comparator.comparing(HomeRow::owner).thenComparing(HomeRow::name).thenComparingLong(HomeRow::id));
        Map<UUID, Integer> perOwner = new LinkedHashMap<>();
        for (HomeRow row : rows) {
            String legacy = "player_locations id " + row.id() + " (" + row.owner() + " home '" + row.name() + "')";
            UUID owner = uuid(row.owner());
            if (owner == null) {
                out.add(blocked(Domain.HOME, row.owner() + "/" + row.name(), "invalid owner UUID", null, row.name(), legacy));
                continue;
            }
            String name;
            try {
                name = TravelNames.normalize(row.name());
            } catch (IllegalArgumentException invalid) {
                out.add(blocked(Domain.HOME, owner + "/" + row.name(), "name does not fit Allium's rules (1-32 of A-Z a-z 0-9 _ -)", owner, row.name(), legacy));
                continue;
            }
            byKey.computeIfAbsent(owner + "/" + name, k -> new ArrayList<>()).add(row);
        }
        for (var entry : byKey.entrySet()) {
            List<HomeRow> group = entry.getValue();
            HomeRow row = group.get(0);
            UUID owner = uuid(row.owner());
            String name = TravelNames.normalize(row.name());
            String legacy = "player_locations id " + row.id() + " (" + row.owner() + " home '" + row.name() + "')";
            if (group.size() > 1) {
                for (HomeRow each : group) {
                    out.add(blocked(Domain.HOME, entry.getKey(), "legacy names " + group.stream().map(h -> "'" + h.name() + "'").distinct().toList()
                            + " all become '" + name + "'", owner, each.name(), "player_locations id " + each.id()));
                }
                continue;
            }
            int count = perOwner.merge(owner, 1, Integer::sum);
            if (count > HomePolicy.HARD_CAP) {
                out.add(blocked(Domain.HOME, entry.getKey(), "over the hard cap of " + HomePolicy.HARD_CAP + " homes", owner, name, legacy));
                continue;
            }
            Optional<SavedLocation> location = locate(row.point(), worlds);
            if (location.isEmpty()) {
                out.add(blocked(Domain.HOME, entry.getKey(), unresolved(row.point()), owner, name, legacy));
                continue;
            }
            SavedLocation at = location.get();
            String hash = payload("home", entry.getKey(), at);
            SavedLocation existing = destination.homes().getOrDefault(owner, Map.of()).get(name);
            out.add(decide(Domain.HOME, entry.getKey(), hash, owner, name, at, legacy, existing, destination, false));
        }
    }

    private static void planWarps(LegacyAlliumSnapshot snapshot, Worlds worlds, Destination destination, List<Record> out) {
        Map<String, List<WarpRow>> byName = new LinkedHashMap<>();
        for (WarpRow row : snapshot.warps()) {
            String legacy = "warps '" + row.name() + "'" + (row.creatorName() == null ? "" : " by " + row.creatorName());
            String name;
            try {
                name = TravelNames.normalize(row.name());
            } catch (IllegalArgumentException invalid) {
                out.add(blocked(Domain.WARP, String.valueOf(row.name()), "name does not fit Allium's rules (1-32 of A-Z a-z 0-9 _ -)", null, row.name(), legacy));
                continue;
            }
            byName.computeIfAbsent(name, k -> new ArrayList<>()).add(row);
        }
        for (var entry : byName.entrySet()) {
            List<WarpRow> group = entry.getValue();
            if (group.size() > 1) {
                for (WarpRow each : group) {
                    out.add(blocked(Domain.WARP, entry.getKey(), "legacy warps " + group.stream().map(w -> "'" + w.name() + "'").toList()
                            + " all become '" + entry.getKey() + "'", null, each.name(), "warps '" + each.name() + "'"));
                }
                continue;
            }
            WarpRow row = group.get(0);
            String legacy = "warps '" + row.name() + "'" + (row.creatorName() == null ? "" : " by " + row.creatorName());
            Optional<SavedLocation> location = locate(row.point(), worlds);
            if (location.isEmpty()) {
                out.add(blocked(Domain.WARP, entry.getKey(), unresolved(row.point()), null, entry.getKey(), legacy));
                continue;
            }
            String hash = payload("warp", entry.getKey(), location.get());
            out.add(decide(Domain.WARP, entry.getKey(), hash, null, entry.getKey(), location.get(), legacy,
                    destination.warps().get(entry.getKey()), destination, false));
        }
    }

    private static void planLogouts(LegacyAlliumSnapshot snapshot, Worlds worlds, Destination destination, List<Record> out) {
        for (LogoutRow row : snapshot.logouts()) {
            String legacy = "player_locations id " + row.id() + " (LOGOUT)";
            UUID owner = uuid(row.owner());
            if (owner == null) {
                out.add(blocked(Domain.LOGOUT, row.owner(), "invalid owner UUID", null, null, legacy));
                continue;
            }
            Optional<SavedLocation> location = locate(row.point(), worlds);
            if (location.isEmpty()) {
                out.add(blocked(Domain.LOGOUT, owner.toString(), unresolved(row.point()), owner, null, legacy));
                continue;
            }
            String hash = payload("logout", owner.toString(), location.get());
            out.add(decide(Domain.LOGOUT, owner.toString(), hash, owner, null, location.get(), legacy,
                    destination.logouts().get(owner), destination, true));
        }
    }

    private static Record decide(Domain domain, String key, String hash, UUID owner, String name, SavedLocation at, String legacy,
                                 SavedLocation existing, Destination destination, boolean newerWins) {
        String ledgered = destination.ledger().get(Destination.ledgerKey(domain, key));
        if (ledgered != null) {
            return ledgered.equals(hash)
                    ? new Record(domain, key, Status.REPLAYED, "already imported", hash, owner, name, at, legacy)
                    : new Record(domain, key, Status.CONFLICT, "imported earlier with different data", hash, owner, name, at, legacy);
        }
        if (existing != null) {
            if (existing.equals(at)) return new Record(domain, key, Status.PRESENT, "already there with the same location", hash, owner, name, at, legacy);
            return newerWins
                    ? new Record(domain, key, Status.SKIPPED, "this server saved a newer logout position", hash, owner, name, at, legacy)
                    : new Record(domain, key, Status.CONFLICT, "a different " + domain.id() + " with this name exists; it is kept", hash, owner, name, at, legacy);
        }
        return new Record(domain, key, Status.IMPORT, "", hash, owner, name, at, legacy);
    }

    private static Record blocked(Domain domain, String key, String reason, UUID owner, String name, String legacy) {
        return new Record(domain, key, Status.BLOCKED, reason, "", owner, name, null, legacy);
    }

    private static Optional<SavedLocation> locate(Point p, Worlds worlds) {
        if (p.world() == null || !Double.isFinite(p.x()) || !Double.isFinite(p.y()) || !Double.isFinite(p.z())
                || !Float.isFinite(p.yaw()) || !Float.isFinite(p.pitch())
                || Math.abs(p.x()) > HORIZONTAL_LIMIT || Math.abs(p.z()) > HORIZONTAL_LIMIT) return Optional.empty();
        return worlds.resolve(p.world()).map(w -> new SavedLocation(w.id(), w.name(), p.x(), p.y(), p.z(), p.yaw(), p.pitch()));
    }

    private static String unresolved(Point p) {
        if (p.world() == null) return "no world";
        if (!Double.isFinite(p.x()) || !Double.isFinite(p.y()) || !Double.isFinite(p.z()) || !Float.isFinite(p.yaw()) || !Float.isFinite(p.pitch())
                || Math.abs(p.x()) > HORIZONTAL_LIMIT || Math.abs(p.z()) > HORIZONTAL_LIMIT) return "coordinates outside the world";
        return "world '" + p.world() + "' is not loaded or mapped";
    }

    static UUID uuid(String text) {
        if (text == null || !UUID_TEXT.matcher(text).matches()) return null;
        return UUID.fromString(text);
    }

    static String payload(String domain, String key, SavedLocation at) {
        return sha256(domain + "|" + key + "|" + at.worldId() + "|" + at.worldName() + "|" + Double.toString(at.x()) + "|"
                + Double.toString(at.y()) + "|" + Double.toString(at.z()) + "|" + Float.toString(at.yaw()) + "|" + Float.toString(at.pitch()));
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
