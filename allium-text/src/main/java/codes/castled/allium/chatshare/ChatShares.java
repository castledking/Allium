package codes.castled.allium.chatshare;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Single optional relay. Public channel messages remain with the core relay until an addon accepts them. */
public final class ChatShares {
    private ChatShares() {}
    public interface Relay {
        /** Additional channels must be explicitly routed. The caller still enforces privacy restrictions. */
        default boolean accepts(String channel, boolean primary) { return primary; }
        boolean send(String channel, String player, String text, List<ChatShare> shares);
    }
    private static final AtomicReference<Relay> RELAY = new AtomicReference<>();

    public static AutoCloseable connect(Relay relay) {
        if (!RELAY.compareAndSet(null, Objects.requireNonNull(relay))) throw new IllegalStateException("Chat relay already active");
        return () -> RELAY.compareAndSet(relay, null);
    }

    public static boolean active() { return RELAY.get() != null; }

    public static boolean accepts(String channel, boolean primary) {
        Relay relay = RELAY.get();
        if (relay == null) return false;
        try { return relay.accepts(channel, primary); }
        catch (RuntimeException failure) { return false; }
    }

    public static boolean publish(String channel, String player, String text, List<ChatShare> shares) {
        Relay relay = RELAY.get();
        if (relay == null) return false;
        try {
            return relay.send(channel, player, text, Collections.unmodifiableList(new ArrayList<>(shares)));
        } catch (RuntimeException failed) {
            System.err.println("[Allium] Chat relay failed: " + failed.getClass().getSimpleName());
            return false;
        }
    }
}
