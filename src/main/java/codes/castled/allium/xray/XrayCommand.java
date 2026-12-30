package codes.castled.allium.xray;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.essentials.UtilitySupport;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.CoreCommandSpecs;
import codes.castled.allium.message.Messages;
import codes.castled.allium.naming.PlayerNameVisibility;
import codes.castled.allium.text.TextSender;
import org.bukkit.GameMode;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;

/** Staff controls and history views for ore tracking. */
public final class XrayCommand implements SpecCommandHandler {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private final PluginStart plugin;
    private final XrayService service;

    public XrayCommand(PluginStart plugin, XrayService service) {
        this.plugin = plugin;
        this.service = service;
    }

    @Override public CommandSpec spec() { return CoreCommandSpecs.XRAY; }

    @Override
    public void execute(BukkitCommandContext context) {
        var sender = context.sender();
        String[] args = context.args();
        String action = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        var node = spec().children().stream().filter(candidate -> candidate.matches(action)).findFirst();
        if (node.isEmpty()) {
            if (spec().children().stream().noneMatch(child -> sender.hasPermission(child.permissionNode()))) {
                send(sender, Messages.NO_PERMISSION, "{cmd}", "xray");
            } else context.sendInvalidArgs("/xray");
            return;
        }
        String permission = node.get().permissionNode();
        if (!sender.hasPermission(permission)) {
            send(sender, Messages.NO_PERMISSION, "{cmd}", "xray " + action);
            return;
        }
        try {
            switch (action) {
                case "alerts" -> alerts(sender, args);
                case "blocks" -> blocks(sender, args);
                case "glow" -> glow(sender, args);
                case "log" -> log(sender, permission, args);
                case "stats" -> stats(sender, permission, args);
                case "top" -> top(sender, permission, args);
                case "reload" -> reload(sender, permission, args);
            }
        } catch (IllegalArgumentException invalid) {
            context.sendInvalidArgs("/xray " + action);
        }
    }

    private void alerts(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            send(sender, Messages.PLAYER_ONLY);
            return;
        }
        if (args.length > 2) throw new IllegalArgumentException();
        Boolean requested = args.length == 1 ? null : switch (args[1].toLowerCase(Locale.ROOT)) {
            case "on" -> true;
            case "off" -> false;
            default -> throw new IllegalArgumentException();
        };
        send(sender, service.alerts(player, requested) ? Messages.XRAY_ALERTS_ON : Messages.XRAY_ALERTS_OFF);
    }

    private void glow(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            send(sender, Messages.PLAYER_ONLY);
            return;
        }
        if (args.length > 2) throw new IllegalArgumentException();
        Boolean requested = args.length == 1 ? null : switch (args[1].toLowerCase(Locale.ROOT)) {
            case "on" -> true;
            case "off" -> false;
            default -> throw new IllegalArgumentException();
        };
        if (player.getGameMode() != GameMode.SPECTATOR) {
            send(sender, Messages.XRAY_GLOW_SPECTATOR);
            return;
        }
        send(sender, service.glow(player, requested) ? Messages.XRAY_GLOW_ON : Messages.XRAY_GLOW_OFF);
    }

    private void blocks(CommandSender sender, String[] args) {
        if (args.length > 2) throw new IllegalArgumentException();
        XraySettings current = service.settings();
        if (args.length == 2) {
            var rule = current.rule(args[1]);
            if (rule == null) send(sender, Messages.XRAY_UNKNOWN_ORE, "{ore}", args[1]);
            else blockRow(sender, rule);
            return;
        }
        send(sender, Messages.XRAY_BLOCKS);
        if (current.rules().isEmpty()) send(sender, Messages.XRAY_EMPTY);
        for (var rule : current.rules().values()) blockRow(sender, rule);
    }

    private void blockRow(CommandSender sender, XraySettings.Rule rule) {
        String materials = String.join(", ", rule.materials().stream().map(Enum::name).toList());
        send(sender, Messages.XRAY_BLOCK_ROW, "{id}", rule.id(), "{ore}", rule.name(), "{materials}", materials,
                "{state}", yesNo(rule.enabled()));
        if (rule.threshold() > 0) send(sender, Messages.XRAY_BLOCK_THRESHOLD, "{count}", Integer.toString(rule.threshold()),
                "{seconds}", Integer.toString(rule.seconds()));
    }

    private void log(CommandSender sender, String permission, String[] args) {
        if (args.length > 1 && args[1].equalsIgnoreCase("player")) {
            if (args.length < 3) throw new IllegalArgumentException();
            Filter filter = filter(args, 3);
            resolve(sender, permission, args[2], (id, name) -> showLog(sender, permission, filter, id, name));
            return;
        }
        int first = args.length > 1 && args[1].equalsIgnoreCase("block") ? 2 : 1;
        showLog(sender, permission, filter(args, first), null, null);
    }

    private void showLog(CommandSender sender, String permission, Filter filter, UUID player, String name) {
        service.query(sender, permission, history -> history.log(player, filter.ore(), filter.page()), result -> {
            send(sender, Messages.XRAY_LOG, "{page}", Integer.toString(filter.page()));
            if (result.rows().isEmpty()) send(sender, Messages.XRAY_EMPTY);
            for (var row : result.rows()) {
                send(sender, row.tnt() ? Messages.XRAY_LOG_TNT_ROW : Messages.XRAY_LOG_ROW,
                        "{player}", row.name(), "{ore}", service.settings().display(row.ore()), "{count}", Integer.toString(row.found()),
                        "{time}", DATE.format(Instant.ofEpochMilli(row.time())), "{world}", row.site().world(),
                        "{coordinates}", row.site().coordinates());
            }
            String command = name == null ? "/xray log block" : "/xray log player " + name;
            pages(sender, command + filter.oreArgument(), filter.page(), result.more());
        });
    }

    private void stats(CommandSender sender, String permission, String[] args) {
        if (args.length == 1 && sender instanceof Player player) {
            showStats(sender, permission, player.getUniqueId(), player.getName());
        } else if (args.length == 2) {
            resolve(sender, permission, args[1], (id, name) -> showStats(sender, permission, id, name));
        } else throw new IllegalArgumentException();
    }

    private void showStats(CommandSender sender, String permission, UUID player, String name) {
        service.query(sender, permission, history -> history.stats(player), rows -> {
            send(sender, Messages.XRAY_STATS, "{player}", name);
            if (rows.isEmpty()) send(sender, Messages.XRAY_EMPTY);
            for (var row : rows) send(sender, Messages.XRAY_STATS_ROW, "{ore}", service.settings().display(row.ore()),
                    "{mined}", Long.toString(row.mined()), "{found}", Long.toString(row.found()));
        });
    }

    private void top(CommandSender sender, String permission, String[] args) {
        OreHistory.Metric sort = args.length == 1 ? null : metric(args[1]);
        Filter filter = filter(args, sort == null ? 1 : 2);
        var metric = sort == null ? OreHistory.Metric.MINED : sort;
        service.query(sender, permission, history -> history.top(metric, filter.ore(), filter.page()), result -> {
            send(sender, Messages.XRAY_TOP, "{metric}", plugin.getMessageManager().resolve(metric == OreHistory.Metric.MINED
                            ? Messages.XRAY_MINED : Messages.XRAY_FOUND),
                    "{ore}", filter.ore() == null ? plugin.getMessageManager().resolve(Messages.XRAY_ALL_ORES)
                            : service.settings().display(filter.ore()), "{page}", Integer.toString(filter.page()));
            if (result.rows().isEmpty()) send(sender, Messages.XRAY_EMPTY);
            long rank = (filter.page() - 1L) * OreHistory.PAGE_SIZE;
            for (var row : result.rows()) {
                Player online = plugin.getServer().getPlayer(row.player());
                send(sender, Messages.XRAY_TOP_ROW, "{rank}", Long.toString(++rank),
                        "{player}", online == null ? row.name() : online.getName(), "{count}", Long.toString(row.count()));
            }
            pages(sender, "/xray top " + metric.name().toLowerCase(Locale.ROOT) + filter.oreArgument(), filter.page(), result.more());
        });
    }

    private static OreHistory.Metric metric(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "mined", "destroy" -> OreHistory.Metric.MINED;
            case "found" -> OreHistory.Metric.FOUND;
            default -> null;
        };
    }

    private record Filter(String ore, int page) {
        String oreArgument() { return ore == null ? "" : " " + ore; }
    }

    private Filter filter(String[] args, int first) {
        if (args.length == first) return new Filter(null, 1);
        if (args.length == first + 1 && args[first].matches("-?[0-9]+")) return new Filter(null, page(args[first]));
        if (args.length > first + 2) throw new IllegalArgumentException();
        var rule = service.settings().rule(args[first]);
        String ore = rule != null ? rule.id() : args[first].toLowerCase(Locale.ROOT);
        if (!ore.matches("[a-z0-9_-]{1,48}")) throw new IllegalArgumentException();
        return new Filter(ore, args.length == first + 2 ? page(args[first + 1]) : 1);
    }

    private static int page(String value) {
        int page = Integer.parseInt(value);
        if (page < 1) throw new IllegalArgumentException();
        return page;
    }

    private void pages(CommandSender sender, String command, int page, boolean more) {
        if (page > 1) send(sender, Messages.XRAY_PREVIOUS, "{command}", command + " " + (page - 1));
        if (more && page < Integer.MAX_VALUE) send(sender, Messages.XRAY_NEXT, "{command}", command + " " + (page + 1));
    }

    private void resolve(CommandSender sender, String permission, String target, BiConsumer<UUID, String> action) {
        Player online = plugin.getServer().getPlayerExact(target);
        if (online != null) {
            if (PlayerNameVisibility.canSeeTarget(sender, online)) action.accept(online.getUniqueId(), online.getName());
            else send(sender, Messages.CHAT_PLAYER_NOT_FOUND);
            return;
        }
        var names = plugin.getPlayerNames();
        if (names == null) {
            send(sender, Messages.CHAT_PLAYER_NOT_FOUND);
            return;
        }
        names.resolve(target).whenComplete((found, failure) -> service.reply(sender, permission, () -> {
            if (failure != null) send(sender, Messages.XRAY_STORAGE_FAILED);
            else if (found.isEmpty()) send(sender, Messages.CHAT_PLAYER_NOT_FOUND);
            else {
                var entry = found.get();
                Player current = plugin.getServer().getPlayer(entry.uuid());
                if (current == null || PlayerNameVisibility.canSeeTarget(sender, current)) action.accept(entry.uuid(), entry.name());
                else send(sender, Messages.CHAT_PLAYER_NOT_FOUND);
            }
        }));
    }

    private void reload(CommandSender sender, String permission, String[] args) {
        if (args.length != 1) throw new IllegalArgumentException();
        UtilitySupport.onGlobal(plugin, () -> plugin.reloadConfiguration("xray",
                line -> service.reply(sender, permission, () -> TextSender.send(sender, "&7" + line))));
    }

    @Override
    public Optional<List<String>> customCompletions(CommandSender sender, String label, String[] args) {
        if (args.length < 2) return Optional.empty();
        String action = args[0].toLowerCase(Locale.ROOT);
        if (!sender.hasPermission("allium.xray." + action)) return Optional.of(List.of());
        var ores = service.settings().rules().keySet();
        var choices = new ArrayList<String>();
        switch (action) {
            case "blocks" -> { if (args.length == 2) choices.addAll(ores); }
            case "log" -> {
                if (args.length == 2) {
                    choices.addAll(List.of("block", "player"));
                    choices.addAll(ores);
                } else if (args[1].equalsIgnoreCase("player") && args.length == 3 && plugin.getPlayerNames() != null) {
                    return Optional.of(plugin.getPlayerNames().complete(sender, args[2], 64));
                } else if (args[1].equalsIgnoreCase("block") && args.length == 3
                        || args[1].equalsIgnoreCase("player") && args.length == 4) choices.addAll(ores);
            }
            case "top" -> {
                if (args.length == 2) choices.addAll(List.of("mined", "found"));
                if (args.length == 2 || args.length == 3 && metric(args[1]) != null) choices.addAll(ores);
            }
            default -> { return Optional.empty(); }
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        return Optional.of(choices.stream().distinct().filter(choice -> choice.startsWith(prefix)).sorted().limit(64).toList());
    }

    private String yesNo(boolean yes) {
        return plugin.getMessageManager().resolve(yes ? Messages.INFO_YES : Messages.INFO_NO);
    }

    private void send(CommandSender sender, Messages message, String... args) {
        plugin.getMessageManager().send(sender, message, args);
    }
}
