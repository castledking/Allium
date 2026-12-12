package codes.castled.allium.voting.paper;

import codes.castled.allium.api.AddonConnection;
import codes.castled.allium.api.AlliumAddon;
import codes.castled.allium.command.spec.CommandMessageKeys;
import codes.castled.allium.command.spec.CommandSpec;
import codes.castled.allium.voting.VoteService;
import codes.castled.allium.voting.VoteCommands;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.permissions.Permission;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Voting on Paper: Votifier votes, rewards, the delayed broadcast and the vote page from
 * {@link VoteService}, with {@code /vote} and {@code /votes}. Other plugins can listen for
 * {@link AlliumVoteEvent}.
 */
public final class VotingAddon extends AlliumAddon implements Listener {
    private final List<Permission> registeredPermissions = new java.util.ArrayList<>();
    private VoteService service;
    private PaperVotePlatform platform;
    private AddonConnection allium;

    @Override
    protected void onAddonEnable(AddonConnection connection) {
        allium = connection;
        // Managed addons load after Paper has registered the startup plugins' permissions.
        var plugins = getServer().getPluginManager();
        for (Permission permission : getDescription().getPermissions()) {
            if (plugins.getPermission(permission.getName()) != null) continue;
            plugins.addPermission(permission);
            registeredPermissions.add(permission);
        }
        platform = new PaperVotePlatform(this, connection);
        service = new VoteService(platform);
        VoteCommands commands = new VoteCommands(service);
        service.onVote(counted -> Bukkit.getPluginManager().callEvent(new AlliumVoteEvent(counted.vote().serviceName(),
                counted.site() == null ? null : counted.site().id(), counted.player().id(), counted.player().name(),
                counted.record().total)));
        getServer().getPluginManager().registerEvents(this, this);
        connection.commands().register(new CommandSpec("vote", "voting", "voting", List.of(), "Lists the server lists to vote on",
                "/vote", "/vote", "allium.vote", null, List.of(), List.of(), CommandMessageKeys.ofOutcomes(Map.of())), ctx -> commands.vote(new Sender(ctx.sender())));
        connection.commands().register(new CommandSpec("votes", "voting", "voting", List.of(), "Vote totals, the top voters and vote tools",
                "/votes [player|top [all|month|week|day]]", "/votes <player|top|test|reload|status>", "allium.votes", null,
                List.of(), List.of(),
                CommandMessageKeys.ofOutcomes(Map.of())), ctx -> commands.votes(new Sender(ctx.sender()), ctx.args()),
                ctx -> commands.complete(new Sender(ctx.sender()), ctx.args()));
        service.start();
    }

    @Override
    protected void onAddonDisable() {
        HandlerList.unregisterAll((Listener) this);
        if (service != null) service.stop();
        registeredPermissions.forEach(getServer().getPluginManager()::removePermission);
        registeredPermissions.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        platform.joined(event.getPlayer());
        service.joined(event.getPlayer().getUniqueId(), event.getPlayer().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        platform.quit(event.getPlayer());
    }

    private final class Sender implements VoteCommands.Sender {
        private final CommandSender sender;

        Sender(CommandSender sender) {
            this.sender = sender;
        }

        public UUID id() { return sender instanceof Player p ? p.getUniqueId() : null; }
        public String name() { return sender instanceof Player p ? p.getName() : null; }
        public boolean hasPermission(String permission) { return sender.hasPermission(permission); }
        public Iterable<String> visiblePlayers() {
            return Bukkit.getOnlinePlayers().stream().filter(other -> !(sender instanceof Player p) || p.canSee(other))
                    .map(Player::getName).toList();
        }
        public void send(String text) {
            if (sender instanceof Player player) platform.message(player.getUniqueId(), text);
            else sender.sendMessage(allium.text().legacy(text));
        }
        public void link(String label, String url) {
            if (sender instanceof Player) send("<click:open_url:'" + url + "'>" + label + "</click>");
            else send(label + " " + url);
        }
        public void publicKey(String key) {
            if (sender instanceof Player) send(service.prefixed("{prefix}<click:copy_to_clipboard:'" + key
                    + "'>&b&n[copy the Votifier public key]</click>"));
            else send("Votifier public key: " + key);
        }
    }
}
