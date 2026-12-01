package codes.castled.allium.minecraft;

import codes.castled.allium.brigadier.NativeGlowCommands;
import net.minecraft.ChatFormatting;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * {@code /glow} on Fabric and NeoForge: the vanilla glowing flag for the outline, and its colour from a
 * team that exists only on a private scoreboard and in the packets each player is sent, so no real
 * scoreboard team is touched. Server thread only.
 */
final class MinecraftGlow {
    /** How many ticks rainbow shows each colour. */
    static final int RAINBOW_TICKS = 10;

    private final Scoreboard board = new Scoreboard();
    private final Map<String, PlayerTeam> teams = new HashMap<String, PlayerTeam>();
    private final Map<UUID, String> choices = new HashMap<UUID, String>();
    private final Set<UUID> spectatorOnly = new HashSet<UUID>();
    /** The colour each player is shown in now, for players who glow. */
    private final Map<UUID, String> shown = new HashMap<UUID, String>();
    /** The colour teams each player's client has been told about. */
    private final Map<UUID, Set<String>> known = new HashMap<UUID, Set<String>>();
    private int ticks;

    void set(ServerPlayer player, String choice, MinecraftServer server) {
        if (choice == null) choices.remove(player.getUUID());
        else choices.put(player.getUUID(), choice);
        apply(player, wanted(player), server);
    }

    boolean toggleSpectatorOnly(ServerPlayer player, MinecraftServer server) {
        boolean on = spectatorOnly.add(player.getUUID());
        if (!on) spectatorOnly.remove(player.getUUID());
        apply(player, wanted(player), server);
        return on;
    }

    /** Steps rainbow glows and follows spectator-only players in and out of spectator. */
    void tick(MinecraftServer server) {
        ticks++;
        if (choices.isEmpty()) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (choices.containsKey(player.getUUID())) apply(player, wanted(player), server);
        }
    }

    /** Tells a player who just joined which players glow in which colour. */
    void join(ServerPlayer viewer) {
        Set<String> told = known(viewer.getUUID());
        for (Map.Entry<String, PlayerTeam> entry : teams.entrySet()) {
            if (entry.getValue().getPlayers().isEmpty()) continue;
            viewer.connection.send(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(entry.getValue(), true));
            told.add(entry.getKey());
        }
    }

    /** Glow choices last for the session: a player who leaves stops glowing. */
    void quit(ServerPlayer player, MinecraftServer server) {
        choices.remove(player.getUUID());
        spectatorOnly.remove(player.getUUID());
        apply(player, null, server);
        known.remove(player.getUUID());
    }

    private String wanted(ServerPlayer player) {
        String choice = choices.get(player.getUUID());
        if (choice == null) return null;
        if (spectatorOnly.contains(player.getUUID()) && !player.isSpectator()) return null;
        if (NativeGlowCommands.RAINBOW.equals(choice)) {
            List<String> steps = NativeGlowCommands.RAINBOW_COLORS;
            return steps.get((ticks / RAINBOW_TICKS) % steps.size());
        }
        return choice;
    }

    private void apply(ServerPlayer player, String colour, MinecraftServer server) {
        UUID id = player.getUUID();
        String name = player.getScoreboardName();
        String before = shown.get(id);
        if (player.hasGlowingTag() != (colour != null)) player.setGlowingTag(colour != null);
        if (colour == null ? before == null : colour.equals(before)) return;
        List<ServerPlayer> viewers = new ArrayList<ServerPlayer>(server.getPlayerList().getPlayers());
        if (before != null) {
            PlayerTeam old = team(before);
            old.getPlayers().remove(name);
            for (ServerPlayer viewer : viewers) {
                if (known(viewer.getUUID()).contains(before)) {
                    viewer.connection.send(ClientboundSetPlayerTeamPacket.createPlayerPacket(old, name,
                            ClientboundSetPlayerTeamPacket.Action.REMOVE));
                }
            }
            shown.remove(id);
        }
        if (colour == null) return;
        PlayerTeam team = team(colour);
        team.getPlayers().add(name);
        for (ServerPlayer viewer : viewers) {
            Set<String> told = known(viewer.getUUID());
            if (told.add(colour)) {
                viewer.connection.send(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true));
            } else {
                viewer.connection.send(ClientboundSetPlayerTeamPacket.createPlayerPacket(team, name,
                        ClientboundSetPlayerTeamPacket.Action.ADD));
            }
        }
        shown.put(id, colour);
    }

    private PlayerTeam team(String colour) {
        PlayerTeam team = teams.get(colour);
        if (team == null) {
            Character code = NativeGlowCommands.COLORS.get(colour);
            team = new PlayerTeam(board, "alliumglow_" + (code == null ? 'f' : code));
            ChatFormatting format = ChatFormatting.getByName(colour);
            if (format != null) team.setColor(format);
            teams.put(colour, team);
        }
        return team;
    }

    private Set<String> known(UUID viewer) {
        Set<String> told = known.get(viewer);
        if (told == null) {
            told = new HashSet<String>();
            known.put(viewer, told);
        }
        return told;
    }
}
