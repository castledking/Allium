package codes.castled.allium.discord.bridge;

import codes.castled.allium.chatshare.ChatHost;

import java.io.IOException;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

/** Links are one-to-one. A challenge belongs to one requesting Discord account and one named player. */
final class AccountLinks {
    private final Map<String, UUID> fixed;
    private final Map<String, UUID> linked = new HashMap<>();
    private final Map<String, Challenge> challenges = new HashMap<>();
    private final Map<String, Long> recentlyAsked = new HashMap<>();
    private final Path file;
    private final SecureRandom random = new SecureRandom();
    private final LongSupplier clock;
    private record Challenge(String name, UUID id, String code, long expires) {}

    AccountLinks(Path folder, Map<String, UUID> fixed, LongSupplier clock) throws IOException {
        this.fixed = fixed;
        this.clock = clock;
        this.file = folder.resolve("links.properties");
        if (Files.exists(file)) {
            Properties p = new Properties();
            try (var stream = Files.newInputStream(file)) { p.load(stream); }
            for (String key : p.stringPropertyNames()) {
                UUID id = UUID.fromString(p.getProperty(key));
                if (!fixed.containsKey(key) && !fixed.containsValue(id)) linked.put(key, id);
            }
        }
    }

    synchronized UUID account(String user) { return fixed.getOrDefault(user, linked.get(user)); }

    synchronized CompletableFuture<DiscordPayload> link(ChatHost host, String user, String player, String code) {
        long now = clock.getAsLong();
        if (account(user) != null) return notice("You already have a linked player.");
        if (!player.matches("[A-Za-z0-9_.-]{1,32}")) return notice("Enter your exact Minecraft username.");
        if (!code.isBlank()) {
            Challenge challenge = challenges.remove(user);
            if (challenge == null || challenge.expires() <= now || !challenge.name().equalsIgnoreCase(player)
                    || !challenge.code().equals(code) || fixed.containsValue(challenge.id()) || linked.containsValue(challenge.id()))
                return notice("That request is unavailable or expired. Start a new link request.");
            change(user, challenge.id());
            return notice("Linked " + challenge.name() + ". Inventory commands post publicly in this Discord channel.");
        }
        challenges.values().removeIf(c -> c.expires() <= now);
        recentlyAsked.values().removeIf(expiry -> expiry <= now);
        String name = player.toLowerCase(Locale.ROOT);
        if (recentlyAsked.containsKey(name) || recentlyAsked.size() >= 100 || challenges.size() >= 500)
            return notice("Please wait before requesting another code.");
        recentlyAsked.put(name, now + 60_000);
        String pin = Integer.toString(100000 + random.nextInt(900000));
        String prompt = "[Discord] Only if you requested a link for Discord account " + user
                + ", enter " + pin + " in /link on Discord within 2 minutes. Never share this code.";
        return host.challenge(player, prompt).thenApply(id -> {
            synchronized (this) {
                if (id != null && !linked.containsValue(id) && !fixed.containsValue(id))
                    challenges.put(user, new Challenge(player, id, pin, now + 120_000));
            }
            return DiscordPayload.notice("If this player is online and available, a code was sent in game. Run /link again with the same name and the code.");
        });
    }

    synchronized DiscordPayload unlink(String user) {
        if (fixed.containsKey(user)) return DiscordPayload.notice("This link is managed by server staff.");
        challenges.remove(user);
        change(user, null);
        return DiscordPayload.notice("Your account is unlinked.");
    }

    private void change(String user, UUID id) {
        Properties data = new Properties();
        linked.forEach((k, v) -> data.setProperty(k, v.toString()));
        if (id == null) data.remove(user); else data.setProperty(user, id.toString());
        try {
            Path tmp = Files.createTempFile(file.getParent(), "links-", ".tmp");
            try {
                try (var stream = Files.newOutputStream(tmp)) { data.store(stream, "Discord user IDs to Minecraft UUIDs"); }
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(tmp); }
        } catch (IOException failure) { throw new IllegalStateException("Could not persist link", failure); }
        if (id == null) linked.remove(user); else linked.put(user, id);
    }

    private static CompletableFuture<DiscordPayload> notice(String text) {
        return CompletableFuture.completedFuture(DiscordPayload.notice(text));
    }
}
