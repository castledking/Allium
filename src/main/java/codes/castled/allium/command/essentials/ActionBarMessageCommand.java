package codes.castled.allium.command.essentials;

import codes.castled.allium.PluginStart;
import codes.castled.allium.command.BukkitCommandContext;
import codes.castled.allium.command.SpecCommandHandler;
import codes.castled.allium.command.spec.CommandArgSpec;
import codes.castled.allium.command.spec.CommandMessageKeys;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.command.spec.SuggestionSpec;
import codes.castled.allium.message.Messages;
import codes.castled.allium.moderation.DurationParser;
import codes.castled.allium.naming.PlayerNameVisibility;
import codes.castled.allium.text.TextAnimator;
import codes.castled.allium.text.TextFormatter;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * {@code /actionbarmsg <targets> [-t:<time>] <message>}: shows a message in players' action bar, over
 * what the action bar already shows (such as the AFK bar), which comes back when it ends. Without
 * {@code -t} it shows for a few seconds, like an ordinary action bar message. The text is filled with
 * placeholders for each player who sees it and may use {@code animations.yml}; colours and tags need
 * {@code allium.actionbar.color}. {@code all}, {@code *} and {@code @a} also reach players who join
 * while it lasts. {@code -clear} in place of the message takes it away.
 */
public final class ActionBarMessageCommand implements SpecCommandHandler, Listener {

    static final String USAGE = "/actionbarmsg <player|all|@a|@r|@s> [-t:<time>] <message|-clear>";
    public static final String PERMISSION = "allium.actionbarmsg";
    public static final String COLOR = "allium.actionbar.color";
    static final String OVERLAY = "actionbarmsg";
    static final long DEFAULT_MILLIS = 3_000L;
    static final long MAX_MILLIS = 24L * 60 * 60 * 1000;
    static final List<String> EVERYONE = List.of("all", "*", "@a");

    public static final CommandSpec SPEC = new CommandSpec(
            "actionbarmsg", CommandSpec.DEFAULT_NAMESPACE, "essentials", List.of("abm", "actionbarmessage"),
            "Show a message in players' action bar, optionally for a while",
            USAGE, USAGE, PERMISSION, null,
            List.of(CommandArgSpec.required("targets", PERMISSION, SuggestionSpec.onlinePlayers(PERMISSION)),
                    CommandArgSpec.optional("message", PERMISSION, SuggestionSpec.literals(List.of("-t:10", "-t:1m", "-clear"), PERMISSION))),
            List.of(), CommandMessageKeys.ofOutcomes(Map.of()));

    /** A message for everyone, which players who join while it lasts get too. */
    record Broadcast(String template, long until) {}

    /** What a command line asks for: targets, how long, the text, or {@code clear}. */
    record Request(String targets, long millis, String message, boolean clear) {}

    private final PluginStart plugin;
    private volatile Broadcast broadcast;

    public ActionBarMessageCommand(PluginStart plugin) {
        this.plugin = plugin;
    }

    @Override
    public CommandSpec spec() {
        return SPEC;
    }

    /** Reads {@code args}; null when they do not make a request. */
    static Request parse(String[] args) {
        if (args.length < 2) return null;
        int at = 1;
        long millis = DEFAULT_MILLIS;
        if (args[at].toLowerCase(Locale.ROOT).startsWith("-t:")) {
            OptionalLong parsed = duration(args[at].substring(3));
            if (parsed.isEmpty()) return null;
            millis = parsed.getAsLong();
            at++;
        }
        if (at >= args.length) return null;
        if (at == args.length - 1 && args[at].equalsIgnoreCase("-clear")) return new Request(args[0], 0, "", true);
        String message = String.join(" ", Arrays.copyOfRange(args, at, args.length));
        return message.isBlank() ? null : new Request(args[0], millis, message, false);
    }

    /** {@code 10} (seconds) or {@code 1m30s}; at most a day. */
    static OptionalLong duration(String raw) {
        OptionalLong millis;
        if (raw.matches("\\d{1,9}")) millis = OptionalLong.of(Long.parseLong(raw) * 1000L);
        else millis = DurationParser.parseMillis(raw);
        if (millis.isEmpty() || millis.getAsLong() <= 0 || millis.getAsLong() > MAX_MILLIS) return OptionalLong.empty();
        return millis;
    }

    /** The text as shown: as written with {@link #COLOR}, else without its colours and tags. */
    static String template(String message, boolean colours) {
        return colours ? message : TextFormatter.parse(message).toPlainText();
    }

    @Override
    public void execute(BukkitCommandContext context) {
        CommandSender sender = context.sender();
        Request request = parse(context.args());
        if (request == null) {
            context.sendInvalidArgs(USAGE);
            return;
        }
        TextAnimator animator = plugin.getTextAnimator();
        if (animator == null) {
            UtilitySupport.send(plugin, sender, Messages.MODULE_DISABLED);
            return;
        }
        String targets = request.targets().toLowerCase(Locale.ROOT);
        boolean everyone = EVERYONE.contains(targets);
        List<Player> players = everyone ? List.copyOf(plugin.getServer().getOnlinePlayers()) : resolve(sender, request.targets());
        if (players == null) {
            context.sendInvalidArgs(USAGE);
            return;
        }
        if (players.isEmpty() && !everyone) {
            if (request.targets().contains(",") || request.targets().startsWith("@")) UtilitySupport.send(plugin, sender, Messages.ACTIONBAR_NO_TARGETS);
            else UtilitySupport.send(plugin, sender, Messages.PLAYER_NOT_FOUND, "{player}", request.targets());
            return;
        }
        if (request.clear()) {
            if (everyone) broadcast = null;
            for (Player player : players) UtilitySupport.onTarget(plugin, sender, player, () -> animator.clearOverlay(player, OVERLAY));
            UtilitySupport.send(plugin, sender, Messages.ACTIONBAR_CLEARED, "{targets}", describe(players, everyone));
            return;
        }
        String template = template(request.message(), sender.hasPermission(COLOR));
        long until = animator.now() + request.millis();
        if (everyone) broadcast = new Broadcast(template, until);
        for (Player player : players) UtilitySupport.onTarget(plugin, sender, player, () -> animator.showOverlay(player, OVERLAY, template, until));
        String duration = context.args()[1].toLowerCase(Locale.ROOT).startsWith("-t:")
                ? plugin.getMessageManager().resolve(Messages.ACTIONBAR_FOR, "{time}", DurationParser.formatRemaining(request.millis())) : "";
        UtilitySupport.send(plugin, sender, Messages.ACTIONBAR_SHOWN, "{targets}", describe(players, everyone), "{duration}", duration);
    }

    /** Players named by {@code raw} that {@code sender} can see: a name, names split by commas, {@code @r} or {@code @s}; null when it names none of those forms. */
    private List<Player> resolve(CommandSender sender, String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.equals("@s")) return sender instanceof Player self ? List.of(self) : null;
        if (lower.equals("@r")) {
            List<Player> visible = new ArrayList<>();
            for (Player player : plugin.getServer().getOnlinePlayers()) {
                if (PlayerNameVisibility.canSeeTarget(sender, player)) visible.add(player);
            }
            return visible.isEmpty() ? List.of() : List.of(visible.get(ThreadLocalRandom.current().nextInt(visible.size())));
        }
        if (lower.startsWith("@")) return null;
        Set<Player> found = new LinkedHashSet<>();
        for (String name : raw.split(",")) {
            if (name.isBlank()) continue;
            Player player = plugin.getServer().getPlayer(name.trim());
            if (player != null && PlayerNameVisibility.canSeeTarget(sender, player)) found.add(player);
        }
        return List.copyOf(found);
    }

    private String describe(List<Player> players, boolean everyone) {
        if (everyone) return plugin.getMessageManager().resolve(Messages.ACTIONBAR_EVERYONE);
        if (players.size() == 1) return players.get(0).getName();
        return plugin.getMessageManager().resolve(Messages.ACTIONBAR_PLAYERS, "{count}", String.valueOf(players.size()));
    }

    /** A player who joins while a message for everyone lasts sees it too. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void joined(PlayerJoinEvent event) {
        Broadcast current = broadcast;
        TextAnimator animator = plugin.getTextAnimator();
        if (current == null || animator == null) return;
        if (animator.now() >= current.until()) {
            broadcast = null;
            return;
        }
        Player player = event.getPlayer();
        animator.showOverlay(player, OVERLAY, current.template(), current.until());
    }

    Broadcast broadcast() {
        return broadcast;
    }
}
