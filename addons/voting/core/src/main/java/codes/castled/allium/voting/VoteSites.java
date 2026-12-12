package codes.castled.allium.voting;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/** sites.yml: the server lists, and what to do with a vote from a list that is not in it. */
public final class VoteSites {
    /** What happens to a vote whose service name matches no site. */
    public enum UnknownServices {
        /** Refuse it (the list sees an error). */
        REJECT,
        /** Count it toward totals and rewards, under its own service name. */
        ACCEPT
    }

    private final Map<String, VoteSite> byId;
    private final Map<String, VoteSite> byService;
    private final UnknownServices unknown;

    private VoteSites(Map<String, VoteSite> byId, Map<String, VoteSite> byService, UnknownServices unknown) {
        this.byId = byId;
        this.byService = byService;
        this.unknown = unknown;
    }

    public static VoteSites read(VoteSettings file, Consumer<String> warn) {
        UnknownServices unknown = UnknownServices.REJECT;
        String policy = file.string("unknown-services", file.string("unknown-service-policy", "reject")).trim().toUpperCase(Locale.ROOT);
        try {
            unknown = UnknownServices.valueOf(policy);
        } catch (IllegalArgumentException bad) {
            warn.accept("sites.yml: unknown-services must be reject or accept, not " + policy.toLowerCase(Locale.ROOT) + "; using reject.");
        }
        Map<String, VoteSite> byId = new LinkedHashMap<>();
        Map<String, VoteSite> byService = new LinkedHashMap<>();
        VoteSettings sites = file.section("sites");
        for (String key : sites.keys()) {
            VoteSettings site = sites.section(key);
            List<String> services = new ArrayList<>(site.strings(site.contains("services") ? "services" : "service"));
            if (services.isEmpty()) services.add(key);
            String type = site.string("cooldown.type", "rolling").trim().toLowerCase(Locale.ROOT);
            if (type.equals("fixed_daily")) type = "daily";
            boolean rolling = !type.equals("daily");
            if (!type.equals("daily") && !type.equals("rolling")) {
                warn.accept("sites.yml: " + key + ".cooldown.type must be rolling or daily, not " + type + "; using rolling.");
            }
            double hours;
            try {
                hours = Double.parseDouble(site.string("cooldown.hours", site.string("cooldown.rolling-hours", "24")).trim());
                if (!Double.isFinite(hours) || hours <= 0 || hours > 87600) throw new NumberFormatException();
            } catch (NumberFormatException bad) {
                warn.accept("sites.yml: " + key + ".cooldown.hours must be a number; using 24.");
                hours = 24;
            }
            ZoneId zone;
            String zoneName = site.string("cooldown.time-zone", site.string("cooldown.timezone", ""));
            try {
                zone = zoneName.isBlank() ? ZoneId.systemDefault() : ZoneId.of(zoneName.trim());
            } catch (RuntimeException bad) {
                warn.accept("sites.yml: " + key + ".cooldown.time-zone '" + zoneName + "' is not a time zone; using the server's.");
                zone = ZoneId.systemDefault();
            }
            VoteSite parsed = new VoteSite(key, site.string("name", site.string("display-name", key)), services, site.string("url", site.string("vote-url", "")),
                    site.bool("enabled", true), rolling, Duration.ofMinutes(Math.max(1, Math.round(hours * 60))),
                    clamp(site.integer("cooldown.reset-hour", 0), 0, 23), clamp(site.integer("cooldown.reset-minute", 0), 0, 59),
                    zone, site.string("icon", site.string("display-item", "PAPER")));
            if (byId.containsKey(parsed.id())) {
                warn.accept("sites.yml: two sites are named " + parsed.id() + "; keeping the first.");
                continue;
            }
            byId.put(parsed.id(), parsed);
            for (String service : parsed.services()) {
                String norm = service.trim().toLowerCase(Locale.ROOT);
                VoteSite taken = byService.putIfAbsent(norm, parsed);
                if (taken != null && taken != parsed) {
                    warn.accept("sites.yml: service '" + service + "' is listed by " + taken.id() + " and " + parsed.id()
                            + "; votes go to " + taken.id() + ".");
                }
            }
        }
        return new VoteSites(Collections.unmodifiableMap(byId), Collections.unmodifiableMap(byService), unknown);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public VoteSite byService(String service) {
        return service == null ? null : byService.get(service.trim().toLowerCase(Locale.ROOT));
    }

    public VoteSite byId(String id) {
        return id == null ? null : byId.get(id.trim().toLowerCase(Locale.ROOT));
    }

    public List<VoteSite> all() {
        return List.copyOf(byId.values());
    }

    public List<VoteSite> enabled() {
        List<VoteSite> out = new ArrayList<>();
        for (VoteSite site : byId.values()) if (site.enabled()) out.add(site);
        return out;
    }

    public boolean accepts(String service) {
        VoteSite site = byService(service);
        return site == null ? unknown == UnknownServices.ACCEPT : site.enabled();
    }

    public UnknownServices unknownServices() {
        return unknown;
    }
}
