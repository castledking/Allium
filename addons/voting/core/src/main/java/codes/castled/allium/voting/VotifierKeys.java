package codes.castled.allium.voting;

import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The Votifier secrets: an RSA key pair for protocol v1 (lists encrypt with the public key) and
 * per-service tokens for protocol v2 (lists sign with the token). Keys are written the way NuVotifier
 * writes them, base64 X.509 and PKCS#8, so they can be copied either way.
 */
public final class VotifierKeys {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final KeyPair rsa;
    private final Map<String, Key> tokens;

    private VotifierKeys(KeyPair rsa, Map<String, Key> tokens) {
        this.rsa = rsa;
        this.tokens = tokens;
    }

    /**
     * Loads {@code keys/public.key} and {@code keys/private.key}, or copies NuVotifier's from
     * {@code nuVotifierRsa} when Allium has none yet, or generates a 2048-bit pair.
     */
    public static VotifierKeys load(Path keys, Path nuVotifierRsa, Map<String, String> tokenText, Consumer<String> info)
            throws IOException, GeneralSecurityException {
        Files.createDirectories(keys);
        KeyPair pair;
        if (Files.isRegularFile(keys.resolve("public.key")) && Files.isRegularFile(keys.resolve("private.key"))) {
            pair = read(keys);
        } else if (nuVotifierRsa != null && Files.isRegularFile(nuVotifierRsa.resolve("public.key"))
                && Files.isRegularFile(nuVotifierRsa.resolve("private.key"))) {
            pair = read(nuVotifierRsa);
            write(keys, pair);
            info.accept("Copied NuVotifier's RSA keys, so server lists set up for NuVotifier keep working.");
        } else {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(new RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4));
            pair = generator.generateKeyPair();
            write(keys, pair);
            info.accept("Generated a Votifier RSA key pair in " + keys.getFileName() + "/.");
        }
        Map<String, Key> parsed = new LinkedHashMap<>();
        tokenText.forEach((service, token) -> {
            if (token != null && !token.isBlank()) parsed.put(service.toLowerCase(java.util.Locale.ROOT), hmac(token.trim()));
        });
        return new VotifierKeys(pair, Collections.unmodifiableMap(parsed));
    }

    private static KeyPair read(Path folder) throws IOException, GeneralSecurityException {
        KeyFactory factory = KeyFactory.getInstance("RSA");
        return new KeyPair(
                factory.generatePublic(new X509EncodedKeySpec(base64(folder.resolve("public.key")))),
                factory.generatePrivate(new PKCS8EncodedKeySpec(base64(folder.resolve("private.key")))));
    }

    private static byte[] base64(Path file) throws IOException {
        return Base64.getMimeDecoder().decode(new String(Files.readAllBytes(file), StandardCharsets.US_ASCII).trim());
    }

    private static void write(Path folder, KeyPair pair) throws IOException {
        Files.write(folder.resolve("public.key"), Base64.getEncoder().encode(pair.getPublic().getEncoded()));
        Path priv = folder.resolve("private.key");
        Files.write(priv, Base64.getEncoder().encode(pair.getPrivate().getEncoded()));
        try {
            Files.setPosixFilePermissions(priv, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException notPosix) {
            // Windows: the file keeps the folder's permissions.
        }
    }

    static Key hmac(String token) {
        return new SecretKeySpec(token.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    /** A new random token, the length NuVotifier uses. */
    public static String newToken() {
        return new BigInteger(130, RANDOM).toString(32);
    }

    public KeyPair rsa() {
        return rsa;
    }

    /** The service's own token, or {@code default}'s. */
    public Key token(String service) {
        if (service != null) {
            Key own = tokens.get(service.toLowerCase(java.util.Locale.ROOT));
            if (own != null) return own;
        }
        return tokens.get("default");
    }

    /** The base64 public key, as server lists ask for it. */
    public String publicKeyText() {
        return Base64.getEncoder().encodeToString(rsa.getPublic().getEncoded());
    }
}
