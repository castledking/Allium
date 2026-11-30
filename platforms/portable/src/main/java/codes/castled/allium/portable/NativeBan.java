package codes.castled.allium.portable;

/** One entry of the server's own ban list, as {@code /banlist} shows it. */
public final class NativeBan {
    /** The player's name, or the address for an IP ban. */
    public final String target;
    public final boolean ip;
    public final String reason;
    public final String source;
    /** When the ban ends, or 0 when it never does. */
    public final long expiresAtMillis;

    public NativeBan(String target, boolean ip, String reason, String source, long expiresAtMillis) {
        this.target = target;
        this.ip = ip;
        this.reason = reason == null ? "" : reason;
        this.source = source == null ? "" : source;
        this.expiresAtMillis = Math.max(0L, expiresAtMillis);
    }

    public boolean isPermanent() {
        return expiresAtMillis == 0L;
    }

    public boolean isExpired(long nowMillis) {
        return expiresAtMillis > 0L && nowMillis >= expiresAtMillis;
    }

    /** Whether {@code text} is an IPv4 or IPv6 address rather than a player name. */
    public static boolean isAddress(String text) {
        if (text == null) return false;
        String trimmed = text.trim();
        if (trimmed.matches("(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)")) return true;
        return trimmed.indexOf(':') >= 0 && trimmed.matches("[0-9A-Fa-f:]{2,39}");
    }
}
