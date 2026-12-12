package codes.castled.allium.voting;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;

/**
 * A server list players vote on. {@code services} are the names the list sends over Votifier (lists
 * are inconsistent about case and domain, so several can map to one site). The cooldown is either
 * rolling (so many hours after the last vote) or a fixed daily reset in a time zone.
 */
public record VoteSite(String id, String name, List<String> services, String url, boolean enabled,
                       boolean rolling, Duration rollingCooldown, int resetHour, int resetMinute, ZoneId zone,
                       String icon) {

    public VoteSite {
        id = id.toLowerCase(Locale.ROOT).trim();
        name = name == null || name.isBlank() ? id : name;
        services = services == null || services.isEmpty() ? List.of(id) : List.copyOf(services);
        url = url == null ? "" : url.trim();
        rollingCooldown = rollingCooldown == null ? Duration.ofHours(24) : rollingCooldown;
        zone = zone == null ? ZoneId.systemDefault() : zone;
        icon = icon == null || icon.isBlank() ? "PAPER" : icon;
    }

    public boolean matches(String service) {
        if (service == null) return false;
        for (String known : services) if (known.equalsIgnoreCase(service.trim())) return true;
        return false;
    }

    /** When the player may vote here again after a vote at {@code lastVote} (epoch millis); 0 means now. */
    public long nextEligible(long lastVote, long now) {
        if (lastVote <= 0) return 0;
        if (rolling) {
            long next = lastVote + rollingCooldown.toMillis();
            return next <= now ? 0 : next;
        }
        ZonedDateTime current = Instant.ofEpochMilli(now).atZone(zone);
        ZonedDateTime todayReset = current.toLocalDate().atTime(resetHour, resetMinute).atZone(zone);
        ZonedDateTime lastReset = current.isBefore(todayReset) ? todayReset.minusDays(1) : todayReset;
        if (lastVote < lastReset.toInstant().toEpochMilli()) return 0;
        return lastReset.plusDays(1).toInstant().toEpochMilli();
    }

    public boolean available(long lastVote, long now) {
        return nextEligible(lastVote, now) == 0;
    }
}
