package codes.castled.allium.brigadier;

import codes.castled.allium.portable.Homes;
import codes.castled.allium.portable.NativeConfig;
import codes.castled.allium.portable.NativeText;
import com.mojang.brigadier.CommandDispatcher;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** A server with no game behind it: sources and players are plain objects, and what is said is recorded. */
final class TestPlatform implements NativePlatform<TestPlatform.Source, TestPlatform.Player> {
    static final class Player {
        final UUID id = UUID.randomUUID();
        final String name;
        boolean op;
        int treeRefreshes;
        final List<NativeText> lines = new ArrayList<>();

        Player(String name, boolean op) {
            this.name = name;
            this.op = op;
        }

        Source source() {
            return new Source(this, op);
        }

        /** Everything said to the player, colour codes removed. */
        List<String> text() {
            List<String> out = new ArrayList<>();
            for (NativeText line : lines) out.add(line.plain().replaceAll("§.", ""));
            return out;
        }
    }

    /** A command source: a player's, or the console's when {@code player} is null. */
    static final class Source {
        final Player player;
        final boolean gamemaster;

        Source(Player player, boolean gamemaster) {
            this.player = player;
            this.gamemaster = gamemaster;
        }
    }

    final Path folder;
    final NativeConfig config;
    final List<Player> online = new ArrayList<>();
    final List<String> console = new ArrayList<>();
    CommandDispatcher<Source> dispatcher;

    TestPlatform(Path folder) {
        this.folder = folder;
        this.config = new NativeConfig(folder);
    }

    Player join(String name, boolean op) {
        Player player = new Player(name, op);
        online.add(player);
        return player;
    }

    Source consoleSource() {
        return new Source(null, true);
    }

    @Override public Path dataDirectory(Source source) { return folder; }
    @Override public NativeConfig config(Source source) { return config; }
    @Override public boolean isGamemaster(Source source) { return source.gamemaster; }
    @Override public Player playerOrNull(Source source) { return source.player; }
    @Override public UUID id(Player player) { return player.id; }
    @Override public String name(Player player) { return player.name; }
    @Override public Collection<Player> onlinePlayers(Source source) { return new ArrayList<>(online); }
    @Override public Homes.Position positionOf(Player player) { return null; }
    @Override public Homes.Position defaultSpawn(Source source) { return null; }
    @Override public boolean teleport(Source source, Player player, Homes.Position destination) { return false; }
    @Override public void reply(Source source, String message) { console.add(message); }
    @Override public void send(Player player, String message) { player.lines.add(NativeText.of(message)); }
    @Override public void send(Player player, NativeText line) { player.lines.add(line); }
    @Override public void broadcast(Source source, String message) { }
    @Override public void heal(Player player) { }
    @Override public void feed(Player player) { }
    @Override public boolean toggleFly(Player player) { return false; }
    @Override public boolean setGameMode(Player player, String mode) { return false; }
    @Override public int seaLevel(Player player) { return 63; }
    @Override public int ping(Player player) { return 0; }
    @Override public boolean setTime(Source source, long ticks) { return false; }
    @Override public boolean setWeather(Source source, String mode) { return false; }
    @Override public void clearInventory(Player player) { }
    @Override public String heldItemId(Player player) { return null; }
    @Override public int heldItemCount(Player player) { return 0; }
    @Override public int consumeHeldItem(Player player) { return 0; }
    @Override public Map<String, Integer> consumeSellableItems(Player player, Predicate<String> sellable) { return Collections.emptyMap(); }
    @Override public Object serverHandle(Source source) { return null; }
    @Override public int maxPlayers(Source source) { return 20; }
    @Override public String serverName(Source source) { return "Test"; }
    @Override public void kick(Player player, String reason) { }
    @Override public boolean isGamemasterPlayer(Player player) { return player.op; }
    @Override public String versionLine(Source source) { return "Allium test"; }
    @Override public CommandDispatcher<Source> commandDispatcher(Source source) { return dispatcher; }
    @Override public void refreshCommands(Player player) { player.treeRefreshes++; }
    @Override public Source sourceOf(Player player) { return player.source(); }
}
