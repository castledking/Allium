package codes.castled.allium.brigadier;

import codes.castled.allium.portable.NativeEconomyBackend;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static codes.castled.allium.brigadier.NativeMessages.say;

/**
 * Money notes ({@code /cheque}, {@link NativeChequeCommands}) and their ledger, {@code cheques.properties}:
 * each note's id is {@code ISSUED} until it is redeemed, so a copied note pays once. The note carries
 * Paper's {@code allium:cheque_id}, {@code cheque_amount_minor} and {@code cheque_signer} keys, but the
 * amount paid is the ledger's. Notes written on Paper live in Paper's database and are refused here.
 * Kept apart from the command, which needs the item library some adapters leave out.
 */
public final class NativeCheques {
    static final String ISSUED = "ISSUED", REDEEMED = "REDEEMED";
    private static final Pattern ID = Pattern.compile("\"?allium:cheque_id\"?\\s*:\\s*\"([0-9a-fA-F-]{36})\"");
    private static final Object LOCK = new Object();

    private NativeCheques() {}

    /** A ledger entry: its state, amount and signer. */
    static final class Entry {
        final String state;
        final BigDecimal amount;
        final String signer;

        Entry(String state, BigDecimal amount, String signer) {
            this.state = state;
            this.amount = amount;
            this.signer = signer;
        }
    }

    /** Records a new note as issued; false when the ledger could not be written. */
    static boolean issue(Path dataDirectory, UUID id, BigDecimal amount, String signer) {
        return write(dataDirectory, id, new Entry(ISSUED, amount, signer));
    }

    /** Forgets a note that was never handed over, as when the inventory filled up meanwhile. */
    static void cancel(Path dataDirectory, UUID id) {
        synchronized (LOCK) {
            Properties ledger = read(dataDirectory);
            if (ledger == null) return;
            ledger.remove(id.toString());
            save(dataDirectory, ledger);
        }
    }

    static Entry entry(Path dataDirectory, UUID id) {
        synchronized (LOCK) {
            Properties ledger = read(dataDirectory);
            String raw = ledger == null ? null : ledger.getProperty(id.toString());
            if (raw == null) return null;
            String[] parts = raw.split(";", 3);
            if (parts.length < 3) return null;
            try {
                return new Entry(parts[0], new BigDecimal(parts[1]), parts[2]);
            } catch (NumberFormatException broken) {
                return null;
            }
        }
    }

    /**
     * Redeems a used note whose item data ({@code rawData}, in /give syntax) names one of Allium's
     * cheques: true when it did, so the use must be cancelled. The note is marked redeemed before the
     * money is paid and {@code consumeOne} takes it from the hand once it is.
     */
    public static <S, P> boolean redeem(NativePlatform<S, P> platform, S source, P player, String rawData, Runnable consumeOne) {
        UUID id = idIn(rawData);
        if (id == null) return false;
        Path data = platform.dataDirectory(source);
        NativeEconomyBackend economy = platform.economyBackend(source);
        synchronized (LOCK) {
            Entry entry = entry(data, id);
            if (entry == null || economy == null) {
                say(platform, source, "economy.cheque-invalid", "{prefix} &cThis cheque is not valid.");
                return true;
            }
            if (!ISSUED.equals(entry.state)) {
                say(platform, source, "economy.cheque-spent", "{prefix} &cThis cheque has already been redeemed or voided.");
                return true;
            }
            if (!write(data, id, new Entry(REDEEMED, entry.amount, entry.signer))) {
                say(platform, source, "economy.cheque-invalid", "{prefix} &cThis cheque is not valid.");
                return true;
            }
            if (economy.addBalance(platform.id(player), platform.name(player), entry.amount) == null) {
                write(data, id, entry);
                say(platform, source, "economy.payment-failed", "{prefix} &cThe payment could not be completed.");
                return true;
            }
            consumeOne.run();
            say(platform, source, "economy.cheque-redeemed", "{prefix} &aRedeemed a cheque for &e{amount} &7(signed by {signer})&a.",
                    "{amount}", economy.formatMoney(entry.amount), "{signer}", NativeChequeText.colour(entry.signer));
            return true;
        }
    }

    /** The cheque id an item's data holds, or null when it is not a note. */
    static UUID idIn(String rawData) {
        if (rawData == null || rawData.isEmpty()) return null;
        Matcher matcher = ID.matcher(rawData);
        if (!matcher.find()) return null;
        try {
            return UUID.fromString(matcher.group(1));
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static boolean write(Path dataDirectory, UUID id, Entry entry) {
        synchronized (LOCK) {
            Properties ledger = read(dataDirectory);
            if (ledger == null) return false;
            ledger.setProperty(id.toString(), entry.state + ";" + entry.amount.toPlainString() + ";" + entry.signer);
            return save(dataDirectory, ledger);
        }
    }

    private static Properties read(Path dataDirectory) {
        Properties ledger = new Properties();
        Path file = dataDirectory.resolve("cheques.properties");
        if (!Files.exists(file)) return ledger;
        try (InputStream in = Files.newInputStream(file)) {
            ledger.load(in);
            return ledger;
        } catch (IOException unreadable) {
            return null;
        }
    }

    private static boolean save(Path dataDirectory, Properties ledger) {
        try {
            Files.createDirectories(dataDirectory);
            Path file = dataDirectory.resolve("cheques.properties");
            Path temp = dataDirectory.resolve("cheques.properties.tmp");
            try (OutputStream out = Files.newOutputStream(temp)) {
                ledger.store(out, "Allium money notes: id=state;amount;signer");
            }
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException failed) {
            return false;
        }
    }
}
