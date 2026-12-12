package codes.castled.allium.voting;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One vote as a server list reports it over Votifier: the list's service name, the Minecraft name,
 * the voter's address and the list's timestamp. Lists send what players typed, so the name is checked
 * against Minecraft's rules before anything is stored.
 */
public record Vote(String serviceName, String username, String address, String timestamp) {
    private static final Pattern VALID_USERNAME = Pattern.compile("^[a-zA-Z0-9_]{1,16}$");

    public Vote {
        serviceName = Objects.requireNonNull(serviceName, "serviceName").trim();
        username = Objects.requireNonNull(username, "username").trim();
        address = address == null ? "" : address.trim();
        timestamp = timestamp == null || timestamp.isBlank() ? String.valueOf(System.currentTimeMillis()) : timestamp.trim();
    }

    public boolean validUsername() {
        return validUsername(username);
    }

    public static boolean validUsername(String username) {
        return username != null && VALID_USERNAME.matcher(username).matches();
    }
}
