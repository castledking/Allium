package codes.castled.allium.voting;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Shared /vote and /votes replies, permissions and completion. Links stay separate from display text. */
public final class VoteCommands {
    public interface Sender {
        UUID id();
        String name();
        boolean hasPermission(String permission);
        Iterable<String> visiblePlayers();
        void send(String message);
        void link(String label, String url);
        void publicKey(String key);
    }

    private static final List<String> ACTIONS = List.of("top", "test", "reload", "status");
    private static final List<String> PERIODS = List.of("all", "month", "week", "day");

    private final VoteService service;

    public VoteCommands(VoteService service) {
        this.service = service;
    }

    public void vote(Sender sender) {
        if (!service.running()) {
            sender.send(service.message("disabled", "{prefix}&cVoting is turned off."));
            return;
        }
        UUID id = sender.id();
        String name = sender.name();
        List<VoteService.SiteStatus> statuses = service.status(id, name);
        if (statuses.isEmpty()) {
            sender.send(service.message("none", "{prefix}&7No voting sites are set up yet."));
            return;
        }
        long ready = statuses.stream().filter(VoteService.SiteStatus::ready).count();
        sender.send(service.message("header", "{prefix}&eVote for us and earn rewards! &7({ready}/{total} ready)")
                .replace("{ready}", String.valueOf(ready)).replace("{total}", String.valueOf(statuses.size())));
        long now = System.currentTimeMillis();
        for (VoteService.SiteStatus status : statuses) {
            String line = status.ready()
                    ? service.message("site-ready", " &a● &f{site} &7- &avote now")
                    : service.message("site-waiting", " &8● &7{site} &8- &7ready in &e{time}")
                            .replace("{time}", VoteService.duration(status.nextEligible() - now));
            line = line.replace("{site}", status.site().name());
            String url = status.site().url();
            if (validUrl(url)) sender.link(line, url);
            else sender.send(line + service.message("site-no-link", " &7(no link set)"));
        }
        String link = id == null ? service.pageUrl() : service.pageLink(id, name);
        if (validUrl(link)) {
            sender.link(service.message("page", "{prefix}&7Your votes, live: ")
                    + service.message("page-link", "&b&nopen your vote page"), link);
        }
    }

    static boolean validUrl(String url) {
        if (url == null || url.indexOf(39) >= 0) return false;
        try {
            java.net.URI uri = java.net.URI.create(url);
            return uri.getHost() != null && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public void votes(Sender sender, String[] args) {
        if (!service.running() && !(args.length > 0 && args[0].equalsIgnoreCase("reload") && sender.hasPermission("allium.votes.admin"))) {
            sender.send(service.message("disabled", "{prefix}&cVoting is turned off."));
            return;
        }
        String first = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (first) {
            case "top" -> top(sender, args.length > 1 ? args[1] : "month");
            case "test" -> {
                if (!admin(sender)) return;
                if (args.length < 2) {
                    sender.send("&7/votes test <player> [site]");
                    return;
                }
                String site = args.length > 2 ? args[2] : null;
                if (!Vote.validUsername(args[1])) {
                    sender.send(service.message("invalid-name", "{prefix}&cEnter a valid Minecraft player name."));
                    return;
                }
                boolean counted = service.test(args[1], site);
                sender.send((counted ? service.message("test-done", "{prefix}&aCounted a test vote for &f{player} &afrom &f{site}&a.")
                        : service.message("test-failed", "{prefix}&cNo site named {site}; see sites.yml."))
                        .replace("{player}", args[1]).replace("{site}", site == null ? "the first site" : site));
            }
            case "reload" -> {
                if (!admin(sender)) return;
                service.reload();
                sender.send(service.running() ? service.message("reloaded", "{prefix}&aReloaded Voting.")
                        : service.message("disabled", "{prefix}&cVoting is turned off."));
            }
            case "status" -> {
                if (!admin(sender)) return;
                sender.send(service.prefixed("{prefix}&7Votifier: " + (service.votifierPort() > 0 ? "&aport " + service.votifierPort() : "&coff")
                        + "&7, vote page: " + (service.pageUrl() != null ? "&a" + service.pageUrl() : "&7off")
                        + "&7, waiting broadcasts: &f" + service.waitingBroadcasts()));
                String key = service.publicKey();
                if (key != null) sender.publicKey(key);
            }
            case "" -> {
                if (sender.id() == null) {
                    sender.send("&7/votes <player|top|test|reload|status>");
                    return;
                }
                stats(sender, sender.id(), sender.name());
            }
            default -> {
                if (!sender.hasPermission("allium.votes.others")) {
                    sender.send("&cYou may only see your own votes.");
                    return;
                }
                VotePlatform.Voter known = service.platform().known(args[0]);
                stats(sender, known == null ? null : known.id(), known == null ? args[0] : known.name());
            }
        }
    }

    private boolean admin(Sender sender) {
        if (sender.hasPermission("allium.votes.admin")) return true;
        sender.send("&cYou do not have permission to do that.");
        return false;
    }

    private void stats(Sender sender, UUID id, String name) {
        VoteStore.PlayerRecord record = service.record(id, name);
        if (record == null) {
            sender.send(service.message("stats-none", "{prefix}&6{player} &7has not voted yet.").replace("{player}", name));
            return;
        }
        sender.send(service.message("stats", "{prefix}&6{player}&7: &f{total} &7votes (&f{month} &7this month), streak &f{streak} &7(best &f{best}&7)")
                .replace("{player}", record.name == null ? name : record.name).replace("{total}", String.valueOf(record.total))
                .replace("{month}", String.valueOf(record.month)).replace("{week}", String.valueOf(record.week))
                .replace("{day}", String.valueOf(record.day)).replace("{streak}", String.valueOf(record.streak))
                .replace("{best}", String.valueOf(record.bestStreak)));
    }

    private void top(Sender sender, String periodText) {
        VoteStore.Period period = VoteStore.Period.parse(periodText);
        if (period == null) {
            sender.send("&7/votes top [all|month|week|day]");
            return;
        }
        List<VoteStore.PlayerRecord> top = service.top(period);
        if (top.isEmpty()) {
            sender.send(service.message("top-empty", "{prefix}&7Nobody has voted in that period yet."));
            return;
        }
        sender.send(service.message("top-header", "{prefix}&eTop voters ({period}):").replace("{period}", period.name().toLowerCase(Locale.ROOT)));
        int rank = 1;
        for (VoteStore.PlayerRecord record : top) {
            int votes = switch (period) {
                case ALL -> record.total;
                case MONTH -> record.month;
                case WEEK -> record.week;
                case DAY -> record.day;
            };
            sender.send(service.message("top-line", " &6{rank}. &f{player} &7- &e{votes}").replace("{rank}", String.valueOf(rank++))
                    .replace("{player}", record.name == null ? "?" : record.name).replace("{votes}", String.valueOf(votes)));
        }
    }

    public List<String> complete(Sender sender, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            String typed = args[0].toLowerCase(Locale.ROOT);
            for (String action : ACTIONS) {
                if ((action.equals("top") || sender.hasPermission("allium.votes.admin")) && action.startsWith(typed)) out.add(action);
            }
            if (sender.hasPermission("allium.votes.others")) {
                for (String player : sender.visiblePlayers()) if (player.toLowerCase(Locale.ROOT).startsWith(typed)) out.add(player);
            }
        } else if (args.length == 2 && args[0].equalsIgnoreCase("top")) {
            for (String period : PERIODS) if (period.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(period);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("test") && sender.hasPermission("allium.votes.admin")) {
            for (String player : sender.visiblePlayers()) out.add(player);
        } else if (args.length == 3 && args[0].equalsIgnoreCase("test") && sender.hasPermission("allium.votes.admin")
                && service.sites() != null) {
            service.sites().enabled().forEach(site -> out.add(site.id()));
        }
        return out;
    }
}
